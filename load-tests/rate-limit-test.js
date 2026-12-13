import http from 'k6/http';
import { Counter } from 'k6/metrics';

const status200 = new Counter('status_200');
const status429 = new Counter('status_429');
const statusOther = new Counter('status_other');

export const options = { vus: 15, duration: '5s' };

export default function () {
  const res = http.get('http://localhost:18081/api/v1/products?page=0&size=5');
  if (res.status === 200) status200.add(1);
  else if (res.status === 429) status429.add(1);
  else statusOther.add(1);
}
