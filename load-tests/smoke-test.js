import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  vus: 2,
  duration: '20s',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<800'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:18080';
let vuToken = null;

export function setup() {
  const res = http.get(`${BASE_URL}/api/v1/products?page=0&size=20`);
  const products = res.json('content') || [];
  return { productIds: products.map((p) => p.id) };
}

function ensureAuth() {
  if (vuToken) return vuToken;
  const email = `smoke_vu${__VU}_${Date.now()}@loadtest.local`;
  const res = http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({ firstName: 'Smoke', lastName: `VU${__VU}`, email, password: 'Password123!' }),
    { headers: { 'Content-Type': 'application/json' }, tags: { name: 'POST /auth/register' } }
  );
  check(res, { 'register 200/201': (r) => r.status === 200 || r.status === 201 });
  vuToken = res.json('token');
  return vuToken;
}

export default function (data) {
  const token = ensureAuth();
  const authHeaders = { headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' } };
  const productId = data.productIds[Math.floor(Math.random() * data.productIds.length)] || 1;

  // 1. Kategoriler
  const catRes = http.get(`${BASE_URL}/api/v1/categories/main`, { tags: { name: 'GET /categories/main' } });
  check(catRes, { 'categories 200': (r) => r.status === 200 });

  // 2. Ürün listesi
  const listRes = http.get(`${BASE_URL}/api/v1/products?page=0&size=10`, { tags: { name: 'GET /products' } });
  check(listRes, { 'products list 200': (r) => r.status === 200 });

  // 3. Ürün detayı (Redis cache)
  const detRes = http.get(`${BASE_URL}/api/v1/products/${productId}`, { tags: { name: 'GET /products/{id}' } });
  check(detRes, { 'product detail 200': (r) => r.status === 200 });

  // 4. Elasticsearch arama
  const searchRes = http.get(`${BASE_URL}/api/v1/products/search?keyword=Laptop`, { tags: { name: 'GET /products/search' } });
  check(searchRes, { 'search 200': (r) => r.status === 200 && r.json('totalElements') > 0 });

  // 5. Sepete ekle -> Sipariş oluştur (PostgreSQL + RabbitMQ)
  const cartRes = http.post(
    `${BASE_URL}/api/v1/cart/items`,
    JSON.stringify({ productId, quantity: 1 }),
    Object.assign({}, authHeaders, { tags: { name: 'POST /cart/items' } })
  );
  check(cartRes, { 'cart add 200/201': (r) => r.status === 200 || r.status === 201 });

  const idemKey = `smoke-${__VU}-${__ITER}-${Date.now()}`;
  const orderRes = http.post(
    `${BASE_URL}/api/v1/orders`,
    null,
    { headers: { Authorization: `Bearer ${token}`, 'Idempotency-Key': idemKey }, tags: { name: 'POST /orders' } }
  );
  check(orderRes, { 'order created 201': (r) => r.status === 201 });

  const myOrdersRes = http.get(`${BASE_URL}/api/v1/orders`, {
    headers: { Authorization: `Bearer ${token}` },
    tags: { name: 'GET /orders' },
  });
  check(myOrdersRes, { 'get orders 200': (r) => r.status === 200 });

  sleep(1);
}
