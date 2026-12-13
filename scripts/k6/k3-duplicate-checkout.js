// K3 (phase 5a): duplicate checkouts under load. 15 buyers, 20 rounds each. In a round the buyer puts one
// product in the cart, then fires 5 checkouts at once: two share one Idempotency-Key (a retry), three have
// none (several browser tabs). Whatever the interleaving, the round must create exactly one checkout:
// every 200 carries the same checkoutId, exactly one 200 lacks `Idempotent-Replayed`, the rest are 422
// (the cart was already emptied). Only the checkouts are measured; the wait for the empty cart is not.
// Each round lasts at least ROUND_SECONDS: 5 checkouts per 1.2 s is under the gateway's rate limit of 5
// requests per second per user, and the batch of 5 is within its burst of 10 (no 429 may appear).
// Run it with scripts/k3-duplicate-checkout.sh against a running stack.
import { check, fail, sleep } from 'k6';
import http from 'k6/http';
import { Counter, Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const KEYCLOAK_URL = __ENV.KEYCLOAK_URL || 'http://localhost:8180';
const PRODUCT_ID = __ENV.PRODUCT_ID;
const VUS = 15;
const ITERATIONS = 20;
const ROUND_SECONDS = 1.2;

const checkoutsCreated = new Counter('checkouts_created');
const checkoutsReplayed = new Counter('checkouts_replayed');
const checkoutsEmptyCart = new Counter('checkouts_empty_cart');
// One sample per round; the threshold fails the run on a single round with 0 or 2+ checkouts.
const oneCheckoutPerRound = new Rate('one_checkout_per_round');

export const options = {
    scenarios: {
        duplicates: {
            executor: 'per-vu-iterations',
            vus: VUS,
            iterations: ITERATIONS,
            maxDuration: '10m',
        },
    },
    thresholds: {
        one_checkout_per_round: ['rate==1'],
        'http_reqs{status:429}': ['count==0'],
        // Always true: listing it makes k6 report checkout latency on its own.
        'http_req_duration{name:checkout}': ['max>=0'],
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function token(username) {
    const response = http.post(`${KEYCLOAK_URL}/realms/marketplace/protocol/openid-connect/token`,
        { grant_type: 'password', client_id: 'marketplace-cli', username, password: username },
        { tags: { name: 'token' } });
    if (response.status !== 200) {
        fail(`no token for ${username}: ${response.status} ${response.body}`);
    }
    return response.json('access_token');
}

function params(bearer, name, extra) {
    return Object.assign({
        headers: { Authorization: `Bearer ${bearer}`, 'Content-Type': 'application/json' },
        tags: { name },
    }, extra);
}

function required(response, status) {
    if (response.status !== status) {
        fail(`${response.request.method} ${response.url}: ${response.status} ${response.body}`);
    }
    return response;
}

export function setup() {
    if (!PRODUCT_ID) {
        fail('PRODUCT_ID is required (scripts/k3-duplicate-checkout.sh creates it)');
    }
    const buyers = [];
    for (let n = 1; n <= VUS; n++) {
        const buyer = token(`buyer${String(n).padStart(2, '0')}`);
        const cart = required(http.get(`${BASE_URL}/api/cart`, params(buyer, 'setup')), 200);
        for (const item of cart.json('items')) {
            required(http.del(`${BASE_URL}/api/cart/items/${item.productId}`, null, params(buyer, 'setup')), 204);
        }
        buyers.push(buyer);
    }
    return { buyers };
}

export default function ({ buyers }) {
    const buyer = buyers[__VU - 1];
    const roundStart = Date.now();

    const added = http.put(`${BASE_URL}/api/cart/items/${PRODUCT_ID}`, JSON.stringify({ quantity: 1 }),
        params(buyer, 'cart'));
    check(added, { 'added to cart': (r) => r.status === 200 });

    const key = `k3-${__VU}-${__ITER}-${Date.now()}`;
    const withKey = params(buyer, 'checkout', { headers: {
        Authorization: `Bearer ${buyer}`, 'Content-Type': 'application/json', 'Idempotency-Key': key } });
    const withoutKey = params(buyer, 'checkout');
    const responses = http.batch([
        ['POST', `${BASE_URL}/api/checkout`, null, withKey],
        ['POST', `${BASE_URL}/api/checkout`, null, withKey],
        ['POST', `${BASE_URL}/api/checkout`, null, withoutKey],
        ['POST', `${BASE_URL}/api/checkout`, null, withoutKey],
        ['POST', `${BASE_URL}/api/checkout`, null, withoutKey],
    ]);

    const answered = responses.every((r) => r.status === 200 || r.status === 422);
    const ok = responses.filter((r) => r.status === 200);
    const created = ok.filter((r) => !r.headers['Idempotent-Replayed']);
    const sameCheckout = new Set(ok.map((r) => r.json('checkoutId'))).size === 1;
    const empty = responses.length - ok.length;
    checkoutsCreated.add(created.length);
    checkoutsReplayed.add(ok.length - created.length);
    checkoutsEmptyCart.add(empty);
    check(responses, { 'every checkout answered 200 or 422': () => answered });
    oneCheckoutPerRound.add(answered && created.length === 1 && sameCheckout);

    // The cart is emptied once the stock is reserved; not measured.
    const deadline = Date.now() + 5000;
    let cartEmpty = false;
    while (!cartEmpty && Date.now() < deadline) {
        const cart = http.get(`${BASE_URL}/api/cart`, params(buyer, 'cart_poll'));
        cartEmpty = cart.status === 200 && cart.json('items').length === 0;
        if (!cartEmpty) {
            sleep(0.1);
        }
    }
    check(cartEmpty, { 'cart empty within 5 s': (e) => e });

    // Pace the round so the buyer stays under the rate limit.
    const rest = ROUND_SECONDS - (Date.now() - roundStart) / 1000;
    if (rest > 0) {
        sleep(rest);
    }
}
