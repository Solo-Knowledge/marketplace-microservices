// K2 (phase 5b): a flash sale of 10 slots, 1,000 buyers click "Buy now" within about one second of the opening.
// setup() gets a token for each of the 1,000 buyers (k2-buyer-0001 ... k2-buyer-1000, made by scripts/k2-flash-sale.sh)
// and creates the sale as seller1: price 29.00, quota 10, opens 15 s after setup, lasts 90 s.
// Buyer roles (index i from 0):
//   i % 10 in {0, 1, 2}: wins and does NOT pay (the order expires, the slot reopens, 4.3 of the design);
//   i % 10 == 5:         a loser clicks again every 2 s until 5 s before the sale ends;
//   the rest:            win and pay (wait for RESERVED, pay, wait for PAID).
// One more VU reads the sale 3 s before it ends: the counter must be 0 by then.
// Latency targets (design 9.3) apply to the `redis` strategy only; the PostgreSQL strategies are for comparison.
// Run it with scripts/k2-flash-sale.sh against a running stack.
import { check, fail, sleep } from 'k6';
import http from 'k6/http';
import { Counter, Gauge, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const KEYCLOAK_URL = __ENV.KEYCLOAK_URL || 'http://localhost:8180';
const PRODUCT_ID = __ENV.PRODUCT_ID;
const SELLER_TOKEN = __ENV.SELLER_TOKEN;
const STRATEGY = __ENV.STRATEGY || 'redis';
const BUYERS = 1000;
const BATCH = 50;
const QUOTA = 10;
const STARTS_IN_MS = 15000;
const SALE_MS = 90000;
const JITTER_MS = 1000;
const RETRY_EVERY_S = 2;
const RETRY_UNTIL_BEFORE_END_MS = 5000;
const RAMP_WINDOW_MS = 2000;

// Answers of "Buy now": 200 is a winner, 409 a loser (SOLD_OUT; ALREADY_USED and SALE_NOT_OPEN are 409 too).
const winner = new Trend('buy_now_winner', true);
const loser = new Trend('buy_now_loser', true);
const fiveXx = new Counter('buy_now_5xx');
const tooMany = new Counter('buy_now_429');
const unexpected = new Counter('buy_now_unexpected');
// "Buy now" answered within RAMP_WINDOW_MS after the opening; divide by 2 s for requests per second.
const firstWindow = new Counter('buy_now_first_2s');
// The sale's `remaining` (the counter) read 3 s before the sale ends.
const remainingBeforeEnd = new Gauge('remaining_before_end');
const paid = new Counter('winners_paid');

const thresholds = {
    buy_now_429: ['count==0'],
    remaining_before_end: ['value==0'],
    // Always true: listing them makes k6 report the "Buy now" requests on their own.
    'http_reqs{name:buy_now}': ['count>=0'],
    'http_req_duration{name:buy_now}': ['max>=0'],
};
if (STRATEGY === 'redis') {
    thresholds.buy_now_loser = ['p(95)<50'];
    thresholds.buy_now_winner = ['p(95)<100'];
}

export const options = {
    setupTimeout: '5m',
    scenarios: {
        // VUs 1 to 1,000 are the buyers; VU 1,001 only reads the sale 3 s before it ends.
        buyers: {
            executor: 'per-vu-iterations',
            vus: BUYERS + 1,
            iterations: 1,
            maxDuration: '5m',
        },
    },
    thresholds,
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function params(bearer, name) {
    return { headers: { Authorization: `Bearer ${bearer}`, 'Content-Type': 'application/json' }, tags: { name } };
}

export function setup() {
    if (!PRODUCT_ID || !SELLER_TOKEN) {
        fail('PRODUCT_ID and SELLER_TOKEN are required (scripts/k2-flash-sale.sh sets them)');
    }
    const tokens = [];
    for (let from = 1; from <= BUYERS; from += BATCH) {
        const requests = [];
        for (let n = from; n < from + BATCH && n <= BUYERS; n++) {
            const username = `k2-buyer-${String(n).padStart(4, '0')}`;
            requests.push(['POST', `${KEYCLOAK_URL}/realms/marketplace/protocol/openid-connect/token`,
                { grant_type: 'password', client_id: 'marketplace-cli', username, password: username },
                { tags: { name: 'token' }, timeout: '60s' }]);
        }
        for (const response of http.batch(requests)) {
            if (response.status !== 200) {
                fail(`no token: ${response.status} ${response.body}`);
            }
            tokens.push(response.json('access_token'));
        }
    }
    const startsAt = Date.now() + STARTS_IN_MS;
    const endsAt = startsAt + SALE_MS;
    const created = http.post(`${BASE_URL}/api/inventory/flash-sales`, JSON.stringify({
        productId: PRODUCT_ID, price: 29.00, quota: QUOTA,
        startsAt: new Date(startsAt).toISOString(), endsAt: new Date(endsAt).toISOString(),
    }), params(SELLER_TOKEN, 'create_sale'));
    if (created.status !== 201) {
        fail(`could not create the flash sale: ${created.status} ${created.body}`);
    }
    return { tokens, saleId: created.json('id'), startsAt, endsAt };
}

function buyNow(token, saleId, startsAt) {
    const response = http.post(`${BASE_URL}/api/flash-sales/${saleId}/orders`, null, params(token, 'buy_now'));
    const status = response.status;
    if (status === 200) {
        winner.add(response.timings.duration);
    } else if (status === 409) {
        loser.add(response.timings.duration);
    } else if (status === 429) {
        tooMany.add(1);
    } else if (status >= 500) {
        fiveXx.add(1);
    } else {
        unexpected.add(1);
        console.warn(`unexpected answer to Buy now (buyer ${__VU}): ${status} ${String(response.body).slice(0, 200)}`);
    }
    if (Date.now() <= startsAt + RAMP_WINDOW_MS) {
        firstWindow.add(1);
    }
    return response;
}

function pay(token, orderId) {
    const reserved = Date.now() + 10000;
    let status = '';
    while (Date.now() < reserved) {
        const order = http.get(`${BASE_URL}/api/orders/${orderId}`, params(token, 'order_poll'));
        status = order.status === 200 ? order.json('status') : `HTTP ${order.status}`;
        if (status === 'RESERVED') {
            break;
        }
        sleep(0.25);
    }
    if (!check(status, { 'order RESERVED within 10 s': (s) => s === 'RESERVED' })) {
        return;
    }
    const started = http.post(`${BASE_URL}/api/orders/${orderId}/pay`, null, params(token, 'pay'));
    if (!check(started, { 'pay accepted': (r) => r.status === 202 })) {
        console.warn(`pay was not accepted: ${started.status} ${String(started.body).slice(0, 200)}`);
        return;
    }
    const done = Date.now() + 20000;
    while (Date.now() < done) {
        const order = http.get(`${BASE_URL}/api/orders/${orderId}`, params(token, 'order_poll'));
        if (order.status === 200 && order.json('status') === 'PAID') {
            paid.add(1);
            return;
        }
        sleep(0.25);
    }
    check(false, { 'order PAID within 20 s': (ok) => ok });
}

export default function (data) {
    if (__VU > BUYERS) {
        observe(data);
    } else {
        buyer(data);
    }
}

function buyer({ tokens, saleId, startsAt, endsAt }) {
    const index = __VU - 1;
    const token = tokens[index];
    const role = index % 10;
    sleep(Math.max(0, startsAt + Math.random() * JITTER_MS - Date.now()) / 1000);

    let response = buyNow(token, saleId, startsAt);
    if (role === 5) {
        // Any answer but a win sends the buyer back to the button: a 409, and also an error (a person clicks again).
        while (response.status !== 200 && Date.now() + RETRY_EVERY_S * 1000 < endsAt - RETRY_UNTIL_BEFORE_END_MS) {
            sleep(RETRY_EVERY_S);
            response = buyNow(token, saleId, startsAt);
        }
    }
    if (response.status === 200 && role > 2) {
        pay(token, response.json('id'));
    }
}

function observe({ saleId, endsAt }) {
    sleep(Math.max(0, endsAt - 3000 - Date.now()) / 1000);
    const sale = http.get(`${BASE_URL}/api/inventory/flash-sales/${saleId}`, params(SELLER_TOKEN, 'sale_read'));
    if (sale.status !== 200) {
        fail(`could not read the flash sale: ${sale.status} ${sale.body}`);
    }
    remainingBeforeEnd.add(sale.json('remaining'));
}
