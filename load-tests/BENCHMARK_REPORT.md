# Performance, Load & Stress Testing Report (k6 + Kubernetes)

## 1. Test Environment & Dataset

* **Target Architecture:** Spring Boot 3 (`ecommerce-api`, `api-gateway`, `notification-service`), PostgreSQL, Redis, Elasticsearch, RabbitMQ, Zipkin deployed on Kubernetes (`namespace: ecommerce`).
* **Autoscaling Policy:** HorizontalPodAutoscaler (`ecommerce-api-hpa`) targeting `50%` CPU utilization (`minReplicas: 1`, `maxReplicas: 4`).
* **Seeded Dataset:** 5 product categories and 100 products persisted in PostgreSQL and indexed into Elasticsearch (`POST /api/v1/products/reindex`).
* **Tooling:** Grafana `k6 v2.4.0` (local CLI for Smoke, Load, Rate-Limit; in-cluster `grafana/k6:latest` pod for Stress testing via Kubernetes `kube-proxy` load balancing).

---

## 2. Executive Benchmark Summary

| Test Suite | Virtual Users (VUs) | Duration | Target Entrypoint | Total Requests | Throughput | Error Rate | `avg` | `p(95)` | `p(99)` | SLA Status |
| :--- | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **Smoke Test** (`smoke-test.js`) | 2 | 20s | `svc/ecommerce-api` (port-forward) | 171 | 8.43 req/s | **0.00%** | 96.07 ms | **383.28 ms** | — | PASS (`p95 < 800ms`) |
| **Load Test** (`load-test.js`) | 50 (40 Read / 10 Write) | 90s | `svc/ecommerce-api` (port-forward) | 11,030 | 122.07 req/s | **0.00%** | 75.60 ms | **198.38 ms** | **325.90 ms** | PASS (`p95 < 500ms`) |
| **Stress Test** (`stress-test.js`) | 150 | 120s | `http://ecommerce-api:8080` (in-cluster) | 38,863 | **323.68 req/s** | **0.00%** | 223.51 ms | **713.27 ms** | — | PASS (`p95 < 2000ms`) |
| **Rate-Limit Test** (`rate-limit-test.js`) | 15 (burst) | 5s | `svc/api-gateway` (port-forward) | 58 | 11.31 req/s | **22.41% (`429`)** | 1.30 s | 3.91 s | — | PASS (`45×200`, `13×429`, `0×5xx`) |

---

## 3. Endpoint-Level Latency Breakdown (Load Test — 50 VU)

Realistic mixed e-commerce traffic (`80%` catalog browsing/search, `20%` authenticated cart + order checkout):

| Endpoint / Flow | Backing Component | `avg` | `med` | `p(90)` | `p(95)` | `max` | SLA Threshold | Result |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `GET /api/v1/products/{id}` | Redis Cache + PostgreSQL | 57.23 ms | 62.07 ms | 102.58 ms | **156.79 ms** | 391.67 ms | `p(95) < 250 ms` | PASS |
| `GET /api/v1/products/search` | Elasticsearch | 87.45 ms | 76.54 ms | 171.66 ms | **201.07 ms** | 4.87 s | `p(95) < 400 ms` | PASS |
| `POST /api/v1/orders` | PostgreSQL + RabbitMQ | 198.88 ms | 193.34 ms | 395.45 ms | **460.74 ms** | 625.25 ms | `p(95) < 800 ms` | PASS |

* **Checks Passed:** `11,019 / 11,019` (`100.00%`), `3,802` complete iterations, `112 MB` response payload transferred.

---

## 4. Kubernetes HPA & Resource Utilization

### 4.1 `kubectl port-forward` vs. In-Cluster Load Balancing
During the local Load Test (`kubectl port-forward`), TCP traffic was pinned to a single backend pod (`ecommerce-api-9fbcb9488-scjm2`), saturating it at `1001m` CPU while the remaining 3 replicas stayed near idle (`47m–63m`). Running `k6` inside the cluster against `http://ecommerce-api:8080` routed traffic through Kubernetes `kube-proxy`, scaling throughput **2.65×** (from `122.07 req/s` to **`323.68 req/s`**) while driving HPA to **`400% / 50%` CPU** across all `4/4` replicas.

### 4.2 Peak Pod Resource Consumption & Stability (150 VU Stress Test)

| Component | Peak CPU | Peak Memory | Restarts | Termination Reason / Exit Code | Observation |
| :--- | :---: | :---: | :---: | :--- | :--- |
| `ecommerce-api` (warm pod) | `1001m` | `540Mi` | `0` | — | Saturated 1 vCPU limit; zero dropped requests |
| `ecommerce-api` (3 scaled pods) | `1002m` | `285Mi` | `2` each | `Error` (`Exit 1`) | Cold-start JVM contention caused probe timeouts |
| `elasticsearch` | `1006m` | `1023Mi` | `3` | `OOMKilled` (`Exit 137`) | Primary tail-latency bottleneck (`max: 30.59s`) |
| `zipkin` | `539m` | `329Mi` | `4` | `Error` (`Exit 3`) | High trace ingestion volume (100% sampling) |
| `rabbitmq` | `456m` | `202Mi` | `0` | — | Transient readiness ping timeout (`1s`), no crash |
| `postgres` | `273m` | `114Mi` | `0` | — | Stable with ample CPU/RAM headroom |
| `redis` | `26m` | `15Mi` | `0` | — | Sub-millisecond cache layer; minimal footprint |
| `api-gateway` | `3m` | `206Mi` | `0` | — | Verified Redis-backed `429` burst protection |
| `notification-service` | `18m` | `162Mi` | `0` | — | Stable async consumer under checkout load |

---

## 5. Bottleneck Root-Cause Analysis & Production Recommendations

1. **Elasticsearch Memory & CPU Saturation (`OOMKilled`, Exit 137):**
   * *Root Cause:* Single-node Elasticsearch hit both its `1000m` CPU ceiling and `~1 GiB` memory limit under sustained concurrent full-text search, triggering kernel OOM kills and causing the `30.59s` tail-latency spike.
   * *Action:* Increase memory limit to `2Gi` (`ES_JAVA_OPTS="-Xms1g -Xmx1g"`), raise CPU limit to `2000m`, and cache hot search keywords in Redis with a short TTL (`30–60s`).
2. **Spring Boot Cold-Start Probe Timeouts (`Error`, Exit 1):**
   * *Root Cause:* When HPA scaled out 3 JVM pods simultaneously under 150 VU host load, Spring context initialization exceeded the readiness/liveness probe timeout (`context deadline exceeded`).
   * *Action:* Add a dedicated `startupProbe` (`failureThreshold: 30`, `periodSeconds: 5`) before liveness/readiness probes activate, configure `-XX:MaxRAMPercentage=75.0`, and stagger scale-up with HPA `behavior.scaleUp.policies`.
3. **Observability Overhead on Zipkin (`Error`, Exit 3):**
   * *Root Cause:* Tracing `100%` of `38,863` requests in 2 minutes overwhelmed the in-memory Zipkin pod.
   * *Action:* Set `management.tracing.sampling.probability=0.1` in production profiles and back Zipkin with persistent storage or an OpenTelemetry Collector with batching.
4. **RabbitMQ Probe Timeout Tuning:**
   * *Root Cause:* `rabbitmq-diagnostics -q ping` timed out at `1s` under heavy host CPU scheduling pressure.
   * *Action:* Increase probe `timeoutSeconds` from `1` to `5`.

---

## 6. How to Reproduce

```powershell
# 1. Smoke Test (2 VUs, 20s)
kubectl port-forward svc/ecommerce-api 18080:8080 -n ecommerce
k6 run load-tests/smoke-test.js

# 2. Load Test (50 VUs, 90s — mixed read/write)
k6 run load-tests/load-test.js

# 3. API Gateway Rate-Limit Verification (15 VUs, 5s)
kubectl port-forward svc/api-gateway 18081:8080 -n ecommerce
k6 run load-tests/rate-limit-test.js

# 4. In-Cluster Stress Test (150 VUs, 120s — true kube-proxy load balancing)
kubectl create configmap k6-scripts --from-file=load-tests/ -n ecommerce --dry-run=client -o yaml | kubectl apply -f -
kubectl run k6-stress -n ecommerce --rm -i --restart=Never --image=grafana/k6:latest --overrides='{"spec":{"containers":[{"name":"k6-stress","image":"grafana/k6:latest","args":["run","-e","BASE_URL=http://ecommerce-api:8080","/scripts/stress-test.js"],"volumeMounts":[{"name":"scripts","mountPath":"/scripts"}]}],"volumes":[{"name":"scripts","configMap":{"name":"k6-scripts"}}]}}'
```