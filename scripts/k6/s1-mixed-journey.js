// S1 (phase 8b-1): a mixed journey under a staircase of virtual users. Each iteration is one of
//   browse (70%): list a page of products, read one;
//   cart   (20%): put one product in the cart, read the cart;
//   buy    (10%): empty the cart, add a product, checkout, wait for RESERVED, pay, wait for PAID, read the order.
// Step 0 is the warm-up (not scored). Step n >= 1 has startVus + (n-1) * stepVus users: rampSeconds of ramp, then
// holdSeconds of hold; the hold is the scored window. Every request carries the tags `action` (browse, cart, buy,
// buy_poll), `step` (from the elapsed time) and `name` (the endpoint).
// VU i uses tokens[i-1]; every request carries a token so the gateway rate limit stays on.
// Mounts: /bench (profiles.json) and /work (tokens.json, products.json from scripts/bench/prepare.sh).
// Env: PROFILE (name in profiles.json s1), RUN_ID, BASE_URL.
import { check, fail, sleep } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { SharedArray } from 'k6/data';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RUN_ID = __ENV.RUN_ID || 'run';
const PROFILE = __ENV.PROFILE || 'probe';
const profiles = JSON.parse(open('/bench/profiles.json'));
const profile = (profiles.s1 || {})[PROFILE];
if (!profile) {
    fail(`no profile s1.${PROFILE} in /bench/profiles.json`);
}
const tokens = new SharedArray('tokens', () => JSON.parse(open('/work/tokens.json')));
const products = new SharedArray('products', () => JSON.parse(open('/work/products.json')));

const { warmupVus, warmupSeconds, startVus, stepVus, steps, rampSeconds, holdSeconds } = profile;
const ACTIONS = ['browse', 'cart', 'buy'];

const checkoutsOk = new Counter('checkouts_ok');
const checkoutsAttempted = new Counter('checkouts_attempted');
const ordersPaid = new Counter('orders_paid');
// Milliseconds from the checkout request to the first read of PAID.
const buyJourney = new Trend('buy_journey', true);

const stages = [
    { duration: `${rampSeconds}s`, target: warmupVus },
    { duration: `${warmupSeconds}s`, target: warmupVus },
];
for (let n = 1; n <= steps; n++) {
    const vus = startVus + (n - 1) * stepVus;
    stages.push({ duration: `${rampSeconds}s`, target: vus }, { duration: `${holdSeconds}s`, target: vus });
}

// Always true: listing them makes k6 report each action by step.
const thresholds = {};
for (const action of ACTIONS) {
    for (let n = 0; n <= steps; n++) {
        thresholds[`http_req_duration{action:${action},step:${n}}`] = ['max>=0'];
        thresholds[`http_reqs{action:${action},step:${n}}`] = ['count>=0'];
    }
}

export const options = {
    scenarios: {
        journey: { executor: 'ramping-vus', startVUs: 0, stages, gracefulRampDown: '30s', gracefulStop: '45s' },
    },
    thresholds,
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max', 'count'],
};

// Step of the test clock: 0 until the warm-up hold ends, then one step per rampSeconds + holdSeconds.
function currentStep() {
    const seconds = exec.instance.currentTestRunDuration / 1000 - rampSeconds - warmupSeconds;
    return seconds < 0 ? 0 : Math.min(steps, 1 + Math.floor(seconds / (rampSeconds + holdSeconds)));
}

function call(method, path, token, action, name, body, extraHeaders, extraParams) {
    const headers = Object.assign({ Authorization: `Bearer ${token}` }, extraHeaders || {});
    let payload = null;
    if (body !== undefined) {
        payload = JSON.stringify(body);
        headers['Content-Type'] = 'application/json';
    }
    return http.request(method, `${BASE_URL}${path}`, payload,
        Object.assign({ headers, tags: { action, step: String(currentStep()), name } }, extraParams || {}));
}

// The order shows up in Order Query a moment after the checkout, so a 404 while polling is not an error. Without
// this the polls alone push the k6 error rate (expected_response="false") past the 1% threshold at any load.
const POLL_STATUSES = { responseCallback: http.expectedStatuses(200, 404) };

function randomProduct() {
    return products[Math.floor(Math.random() * products.length)];
}

function browse(token) {
    const page = Math.floor(Math.random() * 10);
    check(call('GET', `/api/products?page=${page}&size=20`, token, 'browse', 'products_list'),
        { 'products listed': (r) => r.status === 200 });
    check(call('GET', `/api/products/${randomProduct()}`, token, 'browse', 'product_get'),
        { 'product read': (r) => r.status === 200 });
}

function cart(token) {
    check(call('PUT', `/api/cart/items/${randomProduct()}`, token, 'cart', 'cart_put', { quantity: 1 }),
        { 'cart updated': (r) => r.status === 200 });
    check(call('GET', '/api/cart', token, 'cart', 'cart_get'), { 'cart read': (r) => r.status === 200 });
}

// Polls the order until its status is `wanted`; 404 right after the checkout is normal. Returns whether it got there.
function waitFor(token, orderId, wanted, seconds) {
    const deadline = Date.now() + seconds * 1000;
    while (Date.now() < deadline) {
        const order = call('GET', `/api/orders/${orderId}`, token, 'buy_poll', 'order_poll', undefined, undefined,
            POLL_STATUSES);
        if (order.status === 200 && order.json('status') === wanted) {
            return true;
        }
        sleep(0.5);
    }
    return false;
}

function buy(token) {
    const current = call('GET', '/api/cart', token, 'buy', 'cart_get');
    if (current.status === 200) {
        for (const item of current.json('items')) {
            call('DELETE', `/api/cart/items/${item.productId}`, token, 'buy', 'cart_delete');
        }
    }
    call('PUT', `/api/cart/items/${randomProduct()}`, token, 'buy', 'cart_put', { quantity: 1 });

    checkoutsAttempted.add(1);
    const started = Date.now();
    const checkout = call('POST', '/api/checkout', token, 'buy', 'checkout', undefined,
        { 'Idempotency-Key': `${RUN_ID}-${__VU}-${__ITER}` });
    if (!check(checkout, { 'checkout answered 200': (r) => r.status === 200 })) {
        return;
    }
    checkoutsOk.add(1);
    const orderId = checkout.json('orders.0.orderId');
    if (!check(waitFor(token, orderId, 'RESERVED', 10), { 'order RESERVED within 10 s': (ok) => ok })) {
        return;
    }
    const pay = call('POST', `/api/orders/${orderId}/pay`, token, 'buy', 'pay');
    if (!check(pay, { 'pay accepted': (r) => r.status === 202 })) {
        return;
    }
    if (!check(waitFor(token, orderId, 'PAID', 20), { 'order PAID within 20 s': (ok) => ok })) {
        return;
    }
    buyJourney.add(Date.now() - started);
    ordersPaid.add(1);
    call('GET', `/api/orders/${orderId}`, token, 'buy', 'order_get');
}

export default function () {
    const token = tokens[__VU - 1];
    if (!token) {
        fail(`VU ${__VU} has no token: tokens.json holds ${tokens.length}`);
    }
    const dice = Math.random();
    if (dice < 0.7) {
        browse(token);
    } else if (dice < 0.9) {
        cart(token);
    } else {
        buy(token);
    }
    sleep(1 + Math.random() * 2);
}
