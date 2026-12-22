// S2 (phase 8b-1): the flash sale of K2 scaled up in waves. S2 differs from K2 in these ways:
//   - several waves in one run: wave w (from 1) has profile.waves[w-1] buyers, one flash sale on products[w-1]
//     (price 5.00, `quota` slots, opens 15 s after the sale is created, lasts `saleSeconds`);
//   - the waves run one after the other, `gapSeconds` apart, and the load grows with the wave, so the point where
//     the Inventory autoscaler reacts is visible per wave;
//   - every buyer clicks "Buy now" within 1 s of the opening, every loser (409) clicks again every
//     `retryEverySeconds` until 5 s before the sale ends, and every winner pays (RESERVED, pay, PAID);
//   - the buyers come from tokens.json (VU of wave w, iteration i uses tokens[i]), not from Keycloak;
//   - requests carry `wave`, `action` (buy_now, buy_poll, pay) and for "Buy now" `outcome` (winner, loser);
//   - there is no read of the counter: sales.json lets the run check the database after the run.
// All sales are created in setup() as seller1, each one opening at (its creation time + 15 s + the wave's offset), so the opening time comes from the creation time and never from a clock of another machine.
// Mounts: /bench (profiles.json) and /work (tokens.json, products.json, seller-token from scripts/bench/prepare.sh;
// handleSummary writes sales.json there). Env: PROFILE (name in profiles.json s2), RUN_ID, BASE_URL.
import { check, fail, sleep } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { SharedArray } from 'k6/data';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PROFILE = __ENV.PROFILE || 'probe';
const profiles = JSON.parse(open('/bench/profiles.json'));
const profile = (profiles.s2 || {})[PROFILE];
if (!profile) {
    fail(`no profile s2.${PROFILE} in /bench/profiles.json`);
}
const tokens = new SharedArray('tokens', () => JSON.parse(open('/work/tokens.json')));
const products = new SharedArray('products', () => JSON.parse(open('/work/products.json')));
const SELLER_TOKEN = open('/work/seller-token').trim();

const { waves, quota, saleSeconds, gapSeconds, retryEverySeconds } = profile;
const STARTS_IN_S = 15;
const JITTER_MS = 1000;
const RETRY_UNTIL_BEFORE_END_MS = 5000;
const PERIOD_S = saleSeconds + gapSeconds;

// Answers of "Buy now": 200 is a winner, 409 a loser (SOLD_OUT; ALREADY_USED and SALE_NOT_OPEN are 409 too).
const winner = new Trend('buy_now_winner', true);
const loser = new Trend('buy_now_loser', true);
const fiveXx = new Counter('buy_now_5xx');
const tooMany = new Counter('buy_now_429');
const unexpected = new Counter('buy_now_unexpected');
const paid = new Counter('winners_paid');

if (tokens.length < Math.max(...waves)) {
    fail(`the largest wave needs ${Math.max(...waves)} tokens, tokens.json holds ${tokens.length}`);
}
if (products.length < waves.length) {
    fail(`${waves.length} waves need ${waves.length} products, products.json holds ${products.length}`);
}

const scenarios = {};
// buy_now_429 count==0 CAN fail: a 429 makes k6 exit 99, which bench.sh records as k6-error (left out of the
// median). The per-wave thresholds added below are always true: listing them makes k6 report the "Buy now" trends
// of each wave on their own.
const thresholds = { buy_now_429: ['count==0'] };
waves.forEach((buyers, index) => {
    const wave = index + 1;
    scenarios[`wave${wave}`] = {
        executor: 'shared-iterations',
        exec: 'buyer',
        vus: buyers,
        iterations: buyers,
        startTime: `${index * PERIOD_S}s`,
        maxDuration: `${STARTS_IN_S + saleSeconds + 45}s`,
        gracefulStop: '5s',
        env: { WAVE: String(wave) },
    };
    thresholds[`buy_now_winner{wave:${wave}}`] = ['max>=0'];
    thresholds[`buy_now_loser{wave:${wave}}`] = ['max>=0'];
    thresholds[`http_reqs{wave:${wave}}`] = ['count>=0'];
});

export const options = {
    setupTimeout: '5m',
    scenarios,
    thresholds,
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max', 'count'],
};

function params(token, wave, action, name, extraTags, extra) {
    return Object.assign({
        headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
        tags: Object.assign({ wave: String(wave), action, name }, extraTags || {}),
    }, extra || {});
}

// "Buy now" answers 200 or 409 as designed; the order shows up a moment after the click, so a 404 on a poll is normal.
const BUY_NOW_STATUSES = { responseCallback: http.expectedStatuses(200, 409) };
const POLL_STATUSES = { responseCallback: http.expectedStatuses(200, 404) };

export function setup() {
    const sales = [];
    waves.forEach((buyers, index) => {
        const wave = index + 1;
        const productId = products[index];
        // The opening is STARTS_IN_S after this creation plus the wave's offset. The scenario of wave w starts
        // index * PERIOD_S after setup ends, so its buyers are in place before the opening.
        const opensAt = Date.now() + (STARTS_IN_S + index * PERIOD_S) * 1000;
        const endsAt = opensAt + saleSeconds * 1000;
        const response = http.post(`${BASE_URL}/api/inventory/flash-sales`, JSON.stringify({
            productId, price: 5.00, quota,
            startsAt: new Date(opensAt).toISOString(), endsAt: new Date(endsAt).toISOString(),
        }), params(SELLER_TOKEN, wave, 'create_sale', 'create_sale'));
        if (response.status !== 201) {
            fail(`could not create the flash sale of wave ${wave}: ${response.status} ${response.body}`);
        }
        sales.push({ wave, saleId: response.json('id'), productId, quota, opensAt, endsAt });
    });
    return { sales };
}

function buyNow(token, wave, saleId) {
    const response = http.post(`${BASE_URL}/api/flash-sales/${saleId}/orders`, null,
        params(token, wave, 'buy_now', 'buy_now', {}, BUY_NOW_STATUSES));
    const status = response.status;
    const tags = { wave: String(wave) };
    if (status === 200) {
        winner.add(response.timings.duration, tags);
    } else if (status === 409) {
        loser.add(response.timings.duration, tags);
    } else if (status === 429) {
        tooMany.add(1, tags);
    } else if (status >= 500) {
        fiveXx.add(1, tags);
    } else {
        unexpected.add(1, tags);
        console.warn(`unexpected answer to Buy now (wave ${wave}): ${status} ${String(response.body).slice(0, 200)}`);
    }
    return response;
}

function waitFor(token, wave, orderId, wanted, seconds) {
    const deadline = Date.now() + seconds * 1000;
    while (Date.now() < deadline) {
        const order = http.get(`${BASE_URL}/api/orders/${orderId}`,
            params(token, wave, 'buy_poll', 'order_poll', {}, POLL_STATUSES));
        if (order.status === 200 && order.json('status') === wanted) {
            return true;
        }
        sleep(0.25);
    }
    return false;
}

function pay(token, wave, orderId) {
    if (!check(waitFor(token, wave, orderId, 'RESERVED', 10), { 'order RESERVED within 10 s': (ok) => ok })) {
        return;
    }
    const started = http.post(`${BASE_URL}/api/orders/${orderId}/pay`, null, params(token, wave, 'pay', 'pay'));
    if (!check(started, { 'pay accepted': (r) => r.status === 202 })) {
        console.warn(`pay was not accepted: ${started.status} ${String(started.body).slice(0, 200)}`);
        return;
    }
    if (check(waitFor(token, wave, orderId, 'PAID', 20), { 'order PAID within 20 s': (ok) => ok })) {
        paid.add(1, { wave: String(wave) });
    }
}

export function buyer(data) {
    const wave = Number(__ENV.WAVE);
    const sale = data.sales[wave - 1];
    const token = tokens[exec.scenario.iterationInTest];
    sleep(Math.max(0, sale.opensAt + Math.random() * JITTER_MS - Date.now()) / 1000);

    let response = buyNow(token, wave, sale.saleId);
    // A loser goes back to the button until 5 s before the sale ends.
    while (response.status === 409 && Date.now() + retryEverySeconds * 1000 < sale.endsAt - RETRY_UNTIL_BEFORE_END_MS) {
        sleep(retryEverySeconds);
        response = buyNow(token, wave, sale.saleId);
    }
    if (response.status === 200) {
        pay(token, wave, response.json('id'));
    }
}

export function handleSummary(data) {
    const sales = (data.setup_data && data.setup_data.sales) || [];
    return {
        '/work/sales.json': JSON.stringify(sales.map((s) => ({
            wave: s.wave, saleId: s.saleId, productId: s.productId, quota: s.quota,
            opensAt: new Date(s.opensAt).toISOString(), endsAt: new Date(s.endsAt).toISOString(),
        })), null, 1),
    };
}
