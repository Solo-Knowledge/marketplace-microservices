// K5 (phase 4a): a slow inventory service under steady mixed load. Run it with scripts/k5-slow-inventory.sh.
// Three 60 s phases: normal, inventory 5 s late each way (Toxiproxy), normal again.
// Traffic: 70% product list, 20% checkout of one product, 10% stock lookup, at a fixed arrival rate.
// Checkout is the order service's: it answers PENDING without calling inventory, so it should not slow down.
import { check, fail } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const KEYCLOAK_URL = __ENV.KEYCLOAK_URL || 'http://localhost:8180';
const MONOLITH_URL = __ENV.MONOLITH_URL || 'http://localhost:8090';
const ORDER_URL = __ENV.ORDER_URL || 'http://localhost:8084';
const TOXIPROXY_URL = __ENV.TOXIPROXY_URL || 'http://localhost:8474';
const RATE = Number(__ENV.RATE || 50);
const PRE_VUS = Number(__ENV.PRE_VUS || 100);
const MAX_VUS = Number(__ENV.MAX_VUS || 1000);
const LEVEL = __ENV.LEVEL || 'adhoc';
const RESULT = __ENV.RESULT || '/results/k5-level-3-phase-4.json';
const PHASE_SECONDS = 60;
const BUYERS = 20;
const PRODUCTS = 20;
const KINDS = ['view_products', 'checkout', 'view_stock', 'probe_monolith'];
const PHASES = ['1', '2', '3'];
const TIMEOUT = '30s';

const pending = new Rate('checkout_pending');

// One submetric per kind and phase; the thresholds are always true and only make k6 report them.
const thresholds = {};
for (const kind of KINDS) {
    for (const phase of PHASES) {
        thresholds[`http_req_duration{kind:${kind},phase:${phase}}`] = ['max>=0'];
        thresholds[`http_req_failed{kind:${kind},phase:${phase}}`] = ['rate>=0'];
        thresholds[`http_reqs{kind:${kind},phase:${phase}}`] = ['count>=0'];
    }
}
for (const phase of PHASES) {
    thresholds[`checkout_pending{phase:${phase}}`] = ['rate>=0'];
}

export const options = {
    scenarios: {
        load: {
            executor: 'constant-arrival-rate',
            rate: RATE,
            timeUnit: '1s',
            duration: `${3 * PHASE_SECONDS}s`,
            preAllocatedVUs: PRE_VUS,
            maxVUs: MAX_VUS,
        },
        // Straight to the monolith, past the gateway: tells which of the two ran out of threads.
        probe: {
            executor: 'constant-arrival-rate',
            rate: 1,
            timeUnit: '1s',
            duration: `${3 * PHASE_SECONDS}s`,
            preAllocatedVUs: 5,
            maxVUs: 50,
            exec: 'probeMonolith',
        },
        breakers: {
            executor: 'constant-arrival-rate',
            rate: 1,
            timeUnit: '5s',
            duration: `${3 * PHASE_SECONDS}s`,
            preAllocatedVUs: 2,
            maxVUs: 10,
            exec: 'logBreakers',
        },
        slow_inventory: {
            executor: 'shared-iterations',
            vus: 1,
            iterations: 1,
            startTime: `${PHASE_SECONDS}s`,
            exec: 'slowInventory',
        },
        normal_inventory: {
            executor: 'shared-iterations',
            vus: 1,
            iterations: 1,
            startTime: `${2 * PHASE_SECONDS}s`,
            exec: 'normalInventory',
        },
    },
    thresholds,
    summaryTrendStats: ['med', 'p(95)', 'max'],
    setupTimeout: '120s',
};

function token(username) {
    const response = http.post(`${KEYCLOAK_URL}/realms/marketplace/protocol/openid-connect/token`,
        { grant_type: 'password', client_id: 'marketplace-cli', username, password: username });
    if (response.status !== 200) {
        fail(`no token for ${username}: ${response.status} ${response.body}`);
    }
    return response.json('access_token');
}

function json(bearer) {
    return { Authorization: `Bearer ${bearer}`, 'Content-Type': 'application/json' };
}

function required(response, status) {
    if (response.status !== status) {
        fail(`${response.request.method} ${response.url}: ${response.status} ${response.body}`);
    }
    return response;
}

// Seconds since the load started, as a phase tag; setup is not counted.
function phase() {
    const elapsed = (Date.now() - exec.scenario.startTime) / 1000;
    return String(Math.min(3, Math.floor(elapsed / PHASE_SECONDS) + 1));
}

function tags(kind) {
    return { kind, phase: phase() };
}

export function setup() {
    clearToxics('inventory');
    const seller = token('seller1');
    const shop = required(http.post(`${BASE_URL}/api/shops`,
        JSON.stringify({ name: 'K5 load', slug: `k5-${Date.now()}` }), { headers: json(seller) }), 201);
    const products = [];
    for (let i = 0; i < PRODUCTS; i++) {
        const product = required(http.post(`${BASE_URL}/api/products`,
            JSON.stringify({ shopId: shop.json('id'), name: `K5 product ${i}`, price: 10.00 }),
            { headers: json(seller) }), 201).json('id');
        required(http.put(`${BASE_URL}/api/inventory/${product}`, JSON.stringify({ available: 1000000 }),
            { headers: json(seller) }), 200);
        products.push(product);
    }
    const buyers = [];
    for (let n = 1; n <= BUYERS; n++) {
        const buyer = token(`buyer${String(n).padStart(2, '0')}`);
        const cart = required(http.get(`${BASE_URL}/api/cart`, { headers: json(buyer) }), 200);
        for (const item of cart.json('items')) {
            required(http.del(`${BASE_URL}/api/cart/items/${item.productId}`, null, { headers: json(buyer) }), 204);
        }
        buyers.push(buyer);
    }
    return { buyers, products };
}

export default function ({ buyers, products }) {
    const product = products[Math.floor(Math.random() * products.length)];
    const pick = Math.random();
    if (pick < 0.7) {
        const response = http.get(`${BASE_URL}/api/products?page=0&size=20`, { tags: tags('view_products'), timeout: TIMEOUT });
        check(response, { 'products listed': (r) => r.status === 200 });
    } else if (pick < 0.9) {
        const buyer = buyers[exec.scenario.iterationInTest % buyers.length];
        const t = tags('checkout');
        // The cart call is not a checkout: tagged apart so it does not dilute the checkout numbers.
        http.put(`${BASE_URL}/api/cart/items/${product}`, JSON.stringify({ quantity: 1 }),
            { headers: json(buyer), tags: { kind: 'cart', phase: t.phase }, timeout: TIMEOUT });
        const response = http.post(`${BASE_URL}/api/checkout`, null, { headers: json(buyer), tags: t, timeout: TIMEOUT });
        if (response.status === 200) {
            for (const order of response.json('orders')) {
                pending.add(order.status === 'PENDING', { phase: t.phase });
            }
        }
    } else {
        const response = http.get(`${BASE_URL}/api/inventory/${product}`, { tags: tags('view_stock'), timeout: TIMEOUT });
        check(response, { 'stock read': (r) => r.status === 200 });
    }
}

export function probeMonolith() {
    http.get(`${MONOLITH_URL}/api/products?page=0&size=20`, { tags: tags('probe_monolith'), timeout: TIMEOUT });
}

// Breaker states come from the gateway and the order service. Deviation from the plan: the inventory
// service has no breaker, so it exposes none and is not sampled.
export function logBreakers() {
    const t = { kind: 'control', phase: phase() };
    const elapsed = Math.round((Date.now() - exec.scenario.startTime) / 1000);
    const order = http.get(`${ORDER_URL}/actuator/circuitbreakers`, { tags: t, timeout: '4s' });
    const gateway = http.get(`${BASE_URL}/actuator/circuitbreakers`, { tags: t, timeout: '4s' });
    console.log(`BREAKERS ${JSON.stringify({ second: elapsed, order: states(order), gateway: states(gateway) })}`);
}

function states(response) {
    if (response.status !== 200) {
        return `unreachable (${response.status})`;
    }
    const breakers = response.json('circuitBreakers') || {};
    return Object.fromEntries(Object.entries(breakers).map(([name, b]) => [name, b.state]));
}

export function slowInventory() {
    for (const stream of ['upstream', 'downstream']) {
        required(http.post(`${TOXIPROXY_URL}/proxies/inventory/toxics`, JSON.stringify({
            name: `latency_${stream}`, type: 'latency', stream, attributes: { latency: 5000 },
        }), { headers: { 'Content-Type': 'application/json' }, tags: { kind: 'control' } }), 200);
    }
    console.log('TOXIC inventory latency 5000 ms on');
}

export function normalInventory() {
    clearToxics('inventory');
    console.log('TOXIC inventory latency off');
}

function clearToxics(proxy) {
    const toxics = required(http.get(`${TOXIPROXY_URL}/proxies/${proxy}/toxics`, { tags: { kind: 'control' } }), 200);
    for (const toxic of toxics.json()) {
        http.del(`${TOXIPROXY_URL}/proxies/${proxy}/toxics/${toxic.name}`, null, { tags: { kind: 'control' } });
    }
}

function value(data, metric, field) {
    const m = data.metrics[metric];
    return m ? m.values[field] : null;
}

export function handleSummary(data) {
    const rows = [];
    for (const kind of KINDS) {
        for (const phase of PHASES) {
            const sel = `{kind:${kind},phase:${phase}}`;
            rows.push({
                kind, phase: Number(phase),
                requests: value(data, `http_reqs${sel}`, 'count'),
                medianMs: value(data, `http_req_duration${sel}`, 'med'),
                p95Ms: value(data, `http_req_duration${sel}`, 'p(95)'),
                errorRate: value(data, `http_req_failed${sel}`, 'rate'),
            });
        }
    }
    const checkoutPending = PHASES.map((phase) => ({
        phase: Number(phase), rate: value(data, `checkout_pending{phase:${phase}}`, 'rate'),
    }));
    const result = {
        level: LEVEL, rate: RATE, preAllocatedVUs: PRE_VUS, maxVUs: MAX_VUS,
        droppedIterations: value(data, 'dropped_iterations', 'count') || 0,
        maxVUsUsed: value(data, 'vus_max', 'max'),
        rows, checkoutPending,
    };
    const fmt = (v, d) => (v === null || v === undefined ? '-' : Number(v).toFixed(d));
    let table = `\nK5 level ${LEVEL}, ${RATE} req/s, dropped iterations ${result.droppedIterations}\n`;
    table += 'kind            phase  requests  median ms    p95 ms  errors\n';
    for (const r of rows) {
        table += `${r.kind.padEnd(16)}${String(r.phase).padEnd(7)}${fmt(r.requests, 0).padStart(8)}`
            + `${fmt(r.medianMs, 0).padStart(11)}${fmt(r.p95Ms, 0).padStart(10)}`
            + `${(r.errorRate === null ? '-' : (100 * r.errorRate).toFixed(1) + '%').padStart(8)}\n`;
    }
    table += `checkout PENDING: ${checkoutPending.map((c) => `phase ${c.phase} ${c.rate === null ? '-' : (100 * c.rate).toFixed(0) + '%'}`).join(', ')}\n`;
    return { stdout: table, [RESULT]: JSON.stringify(result, null, 2) };
}
