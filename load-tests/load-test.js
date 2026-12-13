import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend } from 'k6/metrics';

const searchDuration = new Trend('custom_search_duration', true);
const detailDuration = new Trend('custom_product_detail_duration', true);
const orderDuration = new Trend('custom_order_create_duration', true);

export const options = {
  scenarios: {
    browse_catalog: {
      executor: 'ramping-vus',
      exec: 'browseCatalog',
      startVUs: 0,
      stages: [
        { duration: '20s', target: 20 },
        { duration: '50s', target: 40 },
        { duration: '20s', target: 0 },
      ],
    },
    checkout_flow: {
      executor: 'ramping-vus',
      exec: 'checkoutFlow',
      startVUs: 0,
      stages: [
        { duration: '20s', target: 5 },
        { duration: '50s', target: 10 },
        { duration: '20s', target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<500', 'p(99)<1000'],
    custom_search_duration: ['p(95)<400'],
    custom_product_detail_duration: ['p(95)<250'],
    custom_order_create_duration: ['p(95)<800'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:18080';
const KEYWORDS = ['Laptop', 'Monitor', 'Kulaklik', 'Klavye', 'Telefon', 'Kamera', 'Saat', 'Tablet'];
let vuToken = null;

export function setup() {
  const res = http.get(`${BASE_URL}/api/v1/products?page=0&size=50`);
  const products = res.json('content') || [];
  return { productIds: products.map((p) => p.id) };
}

export function browseCatalog(data) {
  const productId = data.productIds[Math.floor(Math.random() * data.productIds.length)] || 1;
  const keyword = KEYWORDS[Math.floor(Math.random() * KEYWORDS.length)];
  const page = Math.floor(Math.random() * 5);

  const listRes = http.get(`${BASE_URL}/api/v1/products?page=${page}&size=10`, { tags: { name: 'GET /products' } });
  check(listRes, { 'list 200': (r) => r.status === 200 });

  const detRes = http.get(`${BASE_URL}/api/v1/products/${productId}`, { tags: { name: 'GET /products/{id}' } });
  detailDuration.add(detRes.timings.duration);
  check(detRes, { 'detail 200': (r) => r.status === 200 });

  const searchRes = http.get(`${BASE_URL}/api/v1/products/search?keyword=${keyword}`, { tags: { name: 'GET /products/search' } });
  searchDuration.add(searchRes.timings.duration);
  check(searchRes, { 'search 200': (r) => r.status === 200 });

  sleep(0.4);
}

export function checkoutFlow(data) {
  if (!vuToken) {
    const email = `load_vu${__VU}_${Date.now()}@loadtest.local`;
    const regRes = http.post(
      `${BASE_URL}/api/v1/auth/register`,
      JSON.stringify({ firstName: 'Load', lastName: `VU${__VU}`, email, password: 'Password123!' }),
      { headers: { 'Content-Type': 'application/json' }, tags: { name: 'POST /auth/register' } }
    );
    vuToken = regRes.json('token');
  }

  const productId = data.productIds[Math.floor(Math.random() * data.productIds.length)] || 1;
  const cartRes = http.post(
    `${BASE_URL}/api/v1/cart/items`,
    JSON.stringify({ productId, quantity: 1 }),
    { headers: { Authorization: `Bearer ${vuToken}`, 'Content-Type': 'application/json' }, tags: { name: 'POST /cart/items' } }
  );
  check(cartRes, { 'cart 200/201': (r) => r.status === 200 || r.status === 201 });

  const orderRes = http.post(
    `${BASE_URL}/api/v1/orders`,
    null,
    {
      headers: { Authorization: `Bearer ${vuToken}`, 'Idempotency-Key': `load-${__VU}-${__ITER}-${Date.now()}` },
      tags: { name: 'POST /orders' },
    }
  );
  orderDuration.add(orderRes.timings.duration);
  check(orderRes, { 'order 201': (r) => r.status === 201 });

  sleep(1);
}
