import http from 'k6/http';
import { check } from 'k6';

export const options = {
  stages: [
    { duration: '15s', target: 30 },  // Isınma
    { duration: '60s', target: 120 }, // Yüksek yük (CPU > %50 -> HPA tetikleme)
    { duration: '15s', target: 0 },   // Soğuma
  ],
  thresholds: {
    http_req_duration: ['p(95)<500'],
  },
};

export default function () {
  const res1 = http.get('http://host.docker.internal:8081/api/v1/products');
  check(res1, { 'products status 200': (r) => r.status === 200 });

  const res2 = http.get('http://host.docker.internal:8081/api/v1/categories');
  check(res2, { 'categories status 200': (r) => r.status === 200 });
}
