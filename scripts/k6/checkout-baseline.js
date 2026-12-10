// Checkout baseline (phase 4a): 20 buyers, each looping "put one product in the cart, check out, wait
// until the cart is empty". Only the checkout is measured; the wait (up to 5 s) is not.
// Checkout answers PENDING: the stock is reserved asynchronously afterwards.
// Run it with scripts/k6/run-baseline.sh against a running stack.
import { check, fail, sleep } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { Counter, Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const KEYCLOAK_URL = __ENV.KEYCLOAK_URL || 'http://localhost:8180';
const BUYERS = 20;
const PRODUCTS = 20;
const RAMP_MS = 30000;
const HOLD_MS = 120000;

// Checkouts finished while all 20 buyers were active; divide by 120 s for throughput.
const steadyCheckouts = new Counter('steady_checkouts');
// One sample per iteration; the thresholds below fail the run on a single miss.
const ordersPending = new Rate('orders_pending');
const cartsEmptied = new Rate('carts_emptied_within_5s');

export const options = {
    scenarios: {
        checkout: {
            executor: 'ramping-vus',
            startVUs: 0,
            stages: [
                { duration: '30s', target: BUYERS },
                { duration: '2m', target: BUYERS },
                { duration: '30s', target: 0 },
            ],
        },
    },
    thresholds: {
        http_req_failed: ['rate<0.01'],
        checks: ['rate>0.99'],
        orders_pending: ['rate==1'],
        carts_emptied_within_5s: ['rate==1'],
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
    const seller = token('seller1');
    const shop = required(http.post(`${BASE_URL}/api/shops`,
        JSON.stringify({ name: 'Load test', slug: `k6-${Date.now()}` }), params(seller, 'setup')), 201);

    const products = [];
    for (let i = 0; i < PRODUCTS; i++) {
        const product = required(http.post(`${BASE_URL}/api/products`,
            JSON.stringify({ shopId: shop.json('id'), name: `Load product ${i}`, price: 10.00 }),
            params(seller, 'setup')), 201).json('id');
        // The stock item appears shortly after the product; 404 until then is expected.
        const polling = { responseCallback: http.expectedStatuses(200, 404) };
        let stock;
        for (let attempt = 0; attempt < 50; attempt++) {
            stock = http.put(`${BASE_URL}/api/inventory/${product}`, JSON.stringify({ available: 1000000 }),
                params(seller, 'setup', polling));
            if (stock.status !== 404) {
                break;
            }
            sleep(0.1);
        }
        required(stock, 200);
        products.push(product);
    }

    const buyers = [];
    for (let n = 1; n <= BUYERS; n++) {
        const buyer = token(`buyer${String(n).padStart(2, '0')}`);
        const cart = required(http.get(`${BASE_URL}/api/cart`, params(buyer, 'setup')), 200);
        for (const item of cart.json('items')) {
            required(http.del(`${BASE_URL}/api/cart/items/${item.productId}`, null, params(buyer, 'setup')), 204);
        }
        buyers.push(buyer);
    }
    return { buyers, products };
}

export default function ({ buyers, products }) {
    const buyer = buyers[(exec.vu.idInTest - 1) % buyers.length];
    const product = products[Math.floor(Math.random() * products.length)];

    const added = http.put(`${BASE_URL}/api/cart/items/${product}`, JSON.stringify({ quantity: 1 }),
        params(buyer, 'cart'));
    check(added, { 'added to cart': (r) => r.status === 200 });

    const checkout = http.post(`${BASE_URL}/api/checkout`, null, params(buyer, 'checkout'));
    const ok = check(checkout, {
        'checkout answered 200': (r) => r.status === 200,
        'every order PENDING': (r) => r.status === 200 && r.json('orders').every((o) => o.status === 'PENDING'),
    });

    ordersPending.add(checkout.status === 200 && checkout.json('orders').every((o) => o.status === 'PENDING'));

    const elapsed = exec.instance.currentTestRunDuration;
    if (ok && elapsed >= RAMP_MS && elapsed < RAMP_MS + HOLD_MS) {
        steadyCheckouts.add(1);
    }

    // The cart is emptied once the stock is reserved; not measured (tagged apart from the checkout).
    const deadline = Date.now() + 5000;
    let empty = false;
    while (!empty && Date.now() < deadline) {
        const cart = http.get(`${BASE_URL}/api/cart`, params(buyer, 'cart_poll'));
        empty = cart.status === 200 && cart.json('items').length === 0;
        if (!empty) {
            sleep(0.1);
        }
    }
    check(empty, { 'cart empty within 5 s': (e) => e });
    cartsEmptied.add(empty);
}
