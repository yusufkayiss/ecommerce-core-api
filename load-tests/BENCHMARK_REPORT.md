# Performance, Load & Stress Testing Report (`k6` + Kubernetes)

Comprehensive benchmark, Kubernetes HorizontalPodAutoscaler (HPA) scaling analysis, and bottleneck root-cause report for the **E-Commerce Microservices Platform**.

---

## English

### 1. Test Environment & Dataset

- **Target Architecture:** Spring Boot 3 (`ecommerce-api`, `api-gateway`, `notification-service`), PostgreSQL, Redis, Elasticsearch, RabbitMQ, and Zipkin deployed on Kubernetes (`namespace: ecommerce`).
- **Autoscaling Policy:** HorizontalPodAutoscaler (`ecommerce-api-hpa`) targeting `50%` CPU utilization (`minReplicas: 1`, `maxReplicas: 4`).
- **Seeded Dataset:** 5 product categories and 100 products persisted in PostgreSQL and indexed into Elasticsearch (`POST /api/v1/products/reindex`).
- **Tooling:** Grafana `k6 v2.4.0` (local CLI for Smoke, Load, and Rate-Limit suites; in-cluster `grafana/k6:latest` pod for Stress testing via Kubernetes `kube-proxy` load balancing).

### 2. Executive Benchmark Summary

| Test Suite | VUs | Duration | Target Entrypoint | Total Requests | Throughput | Error Rate | avg / p(95) / p(99) | SLA Status |
| :--- | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: |
| **Smoke Test**<br>(`smoke-test.js`) | `2` | `20s` | `svc/ecommerce-api`<br>*(port-forward)* | `171` | `8.43 req/s` | `0.00%` | `96.07 ms` / `383.28 ms` / `—` | **PASS**<br>(`p95 < 800ms`) |
| **Load Test**<br>(`load-test.js`) | `50`<br>*(40R / 10W)* | `90s` | `svc/ecommerce-api`<br>*(port-forward)* | `11,030` | `122.07 req/s` | `0.00%` | `75.60 ms` / `198.38 ms` / `325.90 ms` | **PASS**<br>(`p95 < 500ms`) |
| **Stress Test**<br>(`stress-test.js`) | `150` | `120s` | `http://ecommerce-api:8080`<br>*(in-cluster)* | `38,863` | `323.68 req/s` | `0.00%` | `223.51 ms` / `713.27 ms` / `—` | **PASS**<br>(`p95 < 2000ms`) |
| **Rate-Limit Test**<br>(`rate-limit-test.js`) | `15`<br>*(burst)* | `5s` | `svc/api-gateway`<br>*(port-forward)* | `58` | `11.31 req/s` | `22.41%`<br>(`429`) | `1.30 s` / `3.91 s` / `—` | **PASS**<br>(`45×200`, `13×429`, `0×5xx`) |

### 3. Endpoint-Level Latency Breakdown (Load Test — 50 VU)

Realistic mixed e-commerce traffic (`80%` catalog browsing/search, `20%` authenticated cart + order checkout):

| Endpoint / Flow | Backing Component | avg | med | p(90) | p(95) | max | SLA Threshold | Result |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `GET /api/v1/products/{id}` | Redis Cache + PostgreSQL | `57.23 ms` | `62.07 ms` | `102.58 ms` | `156.79 ms` | `391.67 ms` | `p(95) < 250 ms` | **PASS** |
| `GET /api/v1/products/search` | Elasticsearch | `87.45 ms` | `76.54 ms` | `171.66 ms` | `201.07 ms` | `4.87 s` | `p(95) < 400 ms` | **PASS** |
| `POST /api/v1/orders` | PostgreSQL + RabbitMQ | `198.88 ms` | `193.34 ms` | `395.45 ms` | `460.74 ms` | `625.25 ms` | `p(95) < 800 ms` | **PASS** |

- **Checks Passed:** `11,019 / 11,019 (100.00%)`, `3,802` complete iterations, `112 MB` response payload transferred.

### 4. Kubernetes HPA & Resource Utilization

#### 4.1 `kubectl port-forward` vs. In-Cluster Load Balancing

During the local Load Test (`kubectl port-forward`), TCP traffic was pinned to a single backend pod (`ecommerce-api-9fbcb9488-scjm2`), saturating it at `1001m` CPU while the remaining 3 replicas stayed near idle (`47m–63m`). Running `k6` inside the cluster against `http://ecommerce-api:8080` routed traffic through Kubernetes `kube-proxy`, scaling throughput **2.65×** (from `122.07 req/s` to `323.68 req/s`) while driving HPA to `400% / 50%` CPU across all `4/4` replicas.

#### 4.2 Peak Pod Resource Consumption & Stability (150 VU Stress Test)

| Component | Peak CPU | Peak Memory | Restarts | Termination Reason / Exit Code | Observation |
| :--- | :---: | :---: | :---: | :--- | :--- |
| `ecommerce-api` *(warm pod)* | `1001m` | `540Mi` | `0` | — | Saturated 1 vCPU limit; zero dropped requests |
| `ecommerce-api` *(3 scaled pods)* | `1002m` | `285Mi` | `2 each` | `Error (Exit 1)` | Cold-start JVM contention caused probe timeouts |
| `elasticsearch` | `1006m` | `1023Mi` | `3` | `OOMKilled (Exit 137)` | Primary tail-latency bottleneck (`max: 30.59s`) |
| `zipkin` | `539m` | `329Mi` | `4` | `Error (Exit 3)` | High trace ingestion volume (100% sampling) |
| `rabbitmq` | `456m` | `202Mi` | `0` | — | Transient readiness ping timeout (`1s`), no crash |
| `postgres` | `273m` | `114Mi` | `0` | — | Stable with ample CPU/RAM headroom |
| `redis` | `26m` | `15Mi` | `0` | — | Sub-millisecond cache layer; minimal footprint |
| `api-gateway` | `3m` | `206Mi` | `0` | — | Verified Redis-backed `429` burst protection |
| `notification-service` | `18m` | `162Mi` | `0` | — | Stable async consumer under checkout load |

### 5. Bottleneck Root-Cause Analysis & Production Recommendations

1. **Elasticsearch Memory & CPU Saturation (`OOMKilled`, Exit 137):**
   - *Root Cause:* Single-node Elasticsearch hit both its `1000m` CPU ceiling and `~1 GiB` memory limit under sustained concurrent full-text search, triggering kernel OOM kills and causing the `30.59s` tail-latency spike.
   - *Action:* Increase memory limit to `2Gi` (`ES_JAVA_OPTS="-Xms1g -Xmx1g"`), raise CPU limit to `2000m`, and cache hot search keywords in Redis with a short TTL (`30–60s`).
2. **Spring Boot Cold-Start Probe Timeouts (`Error`, Exit 1):**
   - *Root Cause:* When HPA scaled out 3 JVM pods simultaneously under 150 VU host load, Spring context initialization exceeded the readiness/liveness probe timeout (`context deadline exceeded`).
   - *Action:* Add a dedicated `startupProbe` (`failureThreshold: 30`, `periodSeconds: 5`) before liveness/readiness probes activate, configure `-XX:MaxRAMPercentage=75.0`, and stagger scale-up with HPA `behavior.scaleUp.policies`.
3. **Observability Overhead on Zipkin (`Error`, Exit 3):**
   - *Root Cause:* Tracing `100%` of `38,863` requests in 2 minutes overwhelmed the in-memory Zipkin pod.
   - *Action:* Set `management.tracing.sampling.probability=0.1` in production profiles and back Zipkin with persistent storage or an OpenTelemetry Collector with batching.
4. **RabbitMQ Probe Timeout Tuning:**
   - *Root Cause:* `rabbitmq-diagnostics -q ping` timed out at `1s` under heavy host CPU scheduling pressure.
   - *Action:* Increase probe `timeoutSeconds` from `1` to `5`.

### 6. How to Reproduce

```bash
# Terminal 1: Forward Core API service port (keep running in background/separate tab)
kubectl port-forward svc/ecommerce-api 18080:8080 -n ecommerce

# Terminal 2: 1. Smoke Test (2 VUs, 20s)
k6 run load-tests/smoke-test.js

# Terminal 2: 2. Load Test (50 VUs, 90s — mixed read/write)
k6 run load-tests/load-test.js

# Terminal 1 (or 3): Forward API Gateway service port for rate-limit verification
kubectl port-forward svc/api-gateway 18081:8080 -n ecommerce

# Terminal 2: 3. API Gateway Rate-Limit Verification (15 VUs, 5s)
k6 run load-tests/rate-limit-test.js

# 4. In-Cluster Stress Test (150 VUs, 120s — true kube-proxy load balancing)
kubectl create configmap k6-scripts --from-file=load-tests/ -n ecommerce --dry-run=client -o yaml | kubectl apply -f -

kubectl run k6-stress -n ecommerce --rm -i --restart=Never --image=grafana/k6:latest \
  --overrides='{"spec":{"containers":[{"name":"k6-stress","image":"grafana/k6:latest","args":["run","/scripts/stress-test.js"],"volumeMounts":[{"name":"scripts","mountPath":"/scripts"}]}],"volumes":[{"name":"scripts","configMap":{"name":"k6-scripts"}}]}}'
```

---

## Türkçe

### 1. Test Ortamı ve Veri Seti

- **Hedef Mimari:** Kubernetes (`namespace: ecommerce`) üzerinde dağıtılmış Spring Boot 3 servisleri (`ecommerce-api`, `api-gateway`, `notification-service`), PostgreSQL, Redis, Elasticsearch, RabbitMQ ve Zipkin.
- **Otomatik Ölçekleme Politikası (HPA):** `%50` CPU kullanım eşiğini hedefleyen HorizontalPodAutoscaler (`ecommerce-api-hpa`, `minReplicas: 1`, `maxReplicas: 4`).
- **Başlangıç Veri Seti:** PostgreSQL veritabanına kaydedilmiş ve Elasticsearch üzerine indekslenmiş (`POST /api/v1/products/reindex`) 5 ürün kategorisi ve 100 ürün.
- **Test Araçları:** Grafana `k6 v2.4.0` (Smoke, Load ve Rate-Limit testleri için yerel CLI; Stress testi için Kubernetes `kube-proxy` yük dengelemesini doğrulayan cluster içi `grafana/k6:latest` pod'u).

### 2. Yönetici Benchmark Özeti

| Test Paketi | Sanal Kullanıcı (VU) | Süre | Hedef Giriş Noktası | Toplam İstek | İşlem Hacmi (Throughput) | Hata Oranı | avg / p(95) / p(99) | SLA Durumu |
| :--- | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: |
| **Smoke Test**<br>(`smoke-test.js`) | `2` | `20s` | `svc/ecommerce-api`<br>*(port-forward)* | `171` | `8.43 req/s` | `%0.00` | `96.07 ms` / `383.28 ms` / `—` | **BAŞARILI**<br>(`p95 < 800ms`) |
| **Load Test**<br>(`load-test.js`) | `50`<br>*(40 Okuma / 10 Yazma)* | `90s` | `svc/ecommerce-api`<br>*(port-forward)* | `11,030` | `122.07 req/s` | `%0.00` | `75.60 ms` / `198.38 ms` / `325.90 ms` | **BAŞARILI**<br>(`p95 < 500ms`) |
| **Stress Test**<br>(`stress-test.js`) | `150` | `120s` | `http://ecommerce-api:8080`<br>*(cluster içi)* | `38,863` | `323.68 req/s` | `%0.00` | `223.51 ms` / `713.27 ms` / `—` | **BAŞARILI**<br>(`p95 < 2000ms`) |
| **Rate-Limit Test**<br>(`rate-limit-test.js`) | `15`<br>*(ani yük / burst)* | `5s` | `svc/api-gateway`<br>*(port-forward)* | `58` | `11.31 req/s` | `%22.41`<br>(`429`) | `1.30 s` / `3.91 s` / `—` | **BAŞARILI**<br>(`45×200`, `13×429`, `0×5xx`) |

### 3. Endpoint Bazlı Gecikme Dağılımı (Load Test — 50 VU)

Gerçekçi karma e-ticaret trafiği (`%80` katalog gezinme ve arama, `%20` oturum açmış kullanıcı sepet ve sipariş işlemleri):

| Endpoint / Akış | Arka Plan Bileşeni | avg | med | p(90) | p(95) | max | SLA Eşiği | Sonuç |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `GET /api/v1/products/{id}` | Redis Önbellek + PostgreSQL | `57.23 ms` | `62.07 ms` | `102.58 ms` | `156.79 ms` | `391.67 ms` | `p(95) < 250 ms` | **BAŞARILI** |
| `GET /api/v1/products/search` | Elasticsearch | `87.45 ms` | `76.54 ms` | `171.66 ms` | `201.07 ms` | `4.87 s` | `p(95) < 400 ms` | **BAŞARILI** |
| `POST /api/v1/orders` | PostgreSQL + RabbitMQ | `198.88 ms` | `193.34 ms` | `395.45 ms` | `460.74 ms` | `625.25 ms` | `p(95) < 800 ms` | **BAŞARILI** |

- **Doğrulanan Kontroller (Checks Passed):** `11,019 / 11,019 (%100.00)`, `3,802` tam iterasyon, `112 MB` yanıt verisi aktarımı.

### 4. Kubernetes HPA ve Kaynak Kullanımı

#### 4.1 `kubectl port-forward` ve Cluster İçi Yük Dengeleme Karşılaştırması

Yerel Load Test sırasında kullanılan `kubectl port-forward` tüneli, TCP trafiğini tek bir backend pod'una (`ecommerce-api-9fbcb9488-scjm2`) sabitleyerek bu pod'u `1001m` CPU sınırına ulaştırırken diğer 3 replikanın neredeyse boşta (`47m–63m`) kalmasına neden olmuştur. `k6` aracının doğrudan cluster içinde `http://ecommerce-api:8080` adresine karşı çalıştırılması ise trafiği Kubernetes `kube-proxy` üzerinden dağıtarak işlem hacmini **2.65×** artırmış (`122.07 req/s` → `323.68 req/s`) ve HPA'nın `4/4` replikanın tamamında `%400 / %50` CPU seviyesine ölçeklenmesini sağlamıştır.

#### 4.2 Maksimum Pod Kaynak Tüketimi ve Kararlılık (150 VU Stress Test)

| Bileşen | Maks. CPU | Maks. Bellek | Yeniden Başlatma | Sonlanma Nedeni / Çıkış Kodu | Gözlem |
| :--- | :---: | :---: | :---: | :--- | :--- |
| `ecommerce-api` *(hazır pod)* | `1001m` | `540Mi` | `0` | — | 1 vCPU sınırına ulaştı; sıfır kayıp istek |
| `ecommerce-api` *(ölçeklenen 3 pod)* | `1002m` | `285Mi` | `her biri 2` | `Error (Exit 1)` | Cold-start JVM yükü probe zaman aşımına yol açtı |
| `elasticsearch` | `1006m` | `1023Mi` | `3` | `OOMKilled (Exit 137)` | Ana kuyruk gecikmesi darboğazı (`max: 30.59s`) |
| `zipkin` | `539m` | `329Mi` | `4` | `Error (Exit 3)` | Yüksek trace hacmi (%100 örnekleme oranı) |
| `rabbitmq` | `456m` | `202Mi` | `0` | — | Geçici readiness ping gecikmesi (`1s`), çökme yok |
| `postgres` | `273m` | `114Mi` | `0` | — | Geniş CPU/RAM payı ile tam kararlı |
| `redis` | `26m` | `15Mi` | `0` | — | Milisaniye altı önbellek katmanı; düşük ayak izi |
| `api-gateway` | `3m` | `206Mi` | `0` | — | Redis destekli `429` kota koruması doğrulandı |
| `notification-service` | `18m` | `162Mi` | `0` | — | Sipariş yükü altında kararlı asenkron tüketici |

### 5. Darboğaz Kök Neden Analizi ve Production Önerileri

1. **Elasticsearch Bellek ve CPU Doygunluğu (`OOMKilled`, Exit 137):**
   - *Kök Neden:* Tek düğümlü Elasticsearch, yoğun eşzamanlı tam metin arama altında hem `1000m` CPU tavanına hem de `~1 GiB` bellek sınırına ulaşarak çekirdek OOM sonlandırmalarına ve `30.59s` maksimum gecikme sıçramasına neden oldu.
   - *Çözüm:* Bellek sınırını `2Gi` (`ES_JAVA_OPTS="-Xms1g -Xmx1g"`) seviyesine, CPU sınırını `2000m` değerine çıkarın ve sık aranan anahtar kelimeleri kısa TTL (`30–60s`) ile Redis üzerinde önbelleğe alın.
2. **Spring Boot Cold-Start Probe Zaman Aşımları (`Error`, Exit 1):**
   - *Kök Neden:* 150 VU yük altında HPA aynı anda 3 yeni JVM pod'u başlattığında Spring bağlam başlatma süresi readiness/liveness probe süresini aştı (`context deadline exceeded`).
   - *Çözüm:* Liveness/readiness kontrolleri devreye girmeden önce özel bir `startupProbe` (`failureThreshold: 30`, `periodSeconds: 5`) ekleyin, `-XX:MaxRAMPercentage=75.0` ayarlayın ve HPA `behavior.scaleUp.policies` ile kademeli ölçekleme uygulayın.
3. **Zipkin Gözlemlenebilirlik Yükü (`Error`, Exit 3):**
   - *Kök Neden:* 2 dakika içinde `38,863` isteğin `%100` oranında izlenmesi bellek içi (in-memory) Zipkin pod'unu aşırı yükledi.
   - *Çözüm:* Production profillerinde `management.tracing.sampling.probability=0.1` ayarlayın ve Zipkin'i kalıcı depolama veya toplu gönderim (batching) yapan OpenTelemetry Collector ile destekleyin.
4. **RabbitMQ Probe Zaman Aşımı İyileştirmesi:**
   - *Kök Neden:* Yoğun ana makine CPU zamanlaması altında `rabbitmq-diagnostics -q ping` komutu `1s` sınırında zaman aşımına uğradı.
   - *Çözüm:* Probe `timeoutSeconds` değerini `1` saniyeden `5` saniyeye çıkarın.

### 6. Testlerin Yeniden Çalıştırılması

```bash
# Terminal 1: Core API servis portunu yönlendirin (ayrı sekmede açık kalmalıdır)
kubectl port-forward svc/ecommerce-api 18080:8080 -n ecommerce

# Terminal 2: 1. Smoke Test (2 VU, 20s)
k6 run load-tests/smoke-test.js

# Terminal 2: 2. Load Test (50 VU, 90s — karma okuma/yazma)
k6 run load-tests/load-test.js

# Terminal 1 (veya 3): Rate-limit doğrulaması için API Gateway portunu yönlendirin
kubectl port-forward svc/api-gateway 18081:8080 -n ecommerce

# Terminal 2: 3. API Gateway Rate-Limit Doğrulaması (15 VU, 5s)
k6 run load-tests/rate-limit-test.js

# 4. Cluster İçi Stress Test (150 VU, 120s — gerçek kube-proxy yük dengelemesi)
kubectl create configmap k6-scripts --from-file=load-tests/ -n ecommerce --dry-run=client -o yaml | kubectl apply -f -

kubectl run k6-stress -n ecommerce --rm -i --restart=Never --image=grafana/k6:latest \
  --overrides='{"spec":{"containers":[{"name":"k6-stress","image":"grafana/k6:latest","args":["run","/scripts/stress-test.js"],"volumeMounts":[{"name":"scripts","mountPath":"/scripts"}]}],"volumes":[{"name":"scripts","configMap":{"name":"k6-scripts"}}]}}'
```