import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  stages: [
    { duration: '20s', target: 50 },
    { duration: '40s', target: 100 },
    { duration: '40s', target: 150 },
    { duration: '20s', target: 0 },
  ],
  thresholds: {
    http_req_failed: ['rate<0.05'],
    http_req_duration: ['p(95)<2000'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:18080';
const KEYWORDS = ['Laptop', 'Monitor', 'Kulaklik', 'Klavye', 'Telefon', 'Kamera', 'Saat', 'Tablet'];

export function setup() {
  const res = http.get(`${BASE_URL}/api/v1/products?page=0&size=50`);
  const products = res.json('content') || [];
  return { productIds: products.map((p) => p.id) };
}

export default function (data) {
  const productId = data.productIds[Math.floor(Math.random() * data.productIds.length)] || 1;
  const keyword = KEYWORDS[Math.floor(Math.random() * KEYWORDS.length)];

  const r1 = http.get(`${BASE_URL}/api/v1/products?page=0&size=20`, { tags: { name: 'GET /products' } });
  check(r1, { 'products 200': (r) => r.status === 200 });

  const r2 = http.get(`${BASE_URL}/api/v1/products/${productId}`, { tags: { name: 'GET /products/{id}' } });
  check(r2, { 'detail 200': (r) => r.status === 200 });

  const r3 = http.get(`${BASE_URL}/api/v1/products/search?keyword=${keyword}`, { tags: { name: 'GET /products/search' } });
  check(r3, { 'search 200': (r) => r.status === 200 });

  sleep(0.1);
}
