# E-Commerce Microservices Platform & Core API (`ecommerce-core-api`)

**Dil:** [English](README.md) | Türkçe

[![Enterprise CI Pipeline](https://github.com/yusufkayiss/ecommerce-core-api/actions/workflows/ci.yml/badge.svg)](https://github.com/yusufkayiss/ecommerce-core-api/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange?logo=openjdk)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.1-brightgreen?logo=springboot)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791?logo=postgresql&logoColor=white)
![Elasticsearch](https://img.shields.io/badge/Elasticsearch-9.5.7-005571?logo=elasticsearch&logoColor=white)
![RabbitMQ](https://img.shields.io/badge/RabbitMQ-Topic%20%26%20DLX-FF6600?logo=rabbitmq)
![Kubernetes](https://img.shields.io/badge/Kubernetes-HPA%20Ready-326CE5?logo=kubernetes&logoColor=white)

**Spring Boot**, **Spring Cloud Gateway**, **PostgreSQL**, **Redis**, **Elasticsearch**, **RabbitMQ** ve **Kubernetes** ile geliştirilmiş olay güdümlü e-ticaret backend platformu.

## Genel Bakış

Modern e-ticaret sistemleri için tasarlanmış; dağıtık, ölçeklenebilir ve olay güdümlü (event-driven) mikroservis backend platformu. Bu depo, temel iş kurallarını barındıran **Core Domain API** servisini (Kimlik Doğrulama/RBAC, Katalog, Elasticsearch Arama, Sepet, Sipariş ve Saga Stok Orkestrasyonu) ve API Gateway, Notification Service ve Payment Service için **Docker Compose** / **Kubernetes** yapılandırmalarını içerir.

## Mikroservis Ekosistemi

| Servis | GitHub Deposu | Port | Teknoloji Yığını & Sorumluluk |
| :--- | :--- | :---: | :--- |
| **API Gateway** | [`api-gateway`](https://github.com/yusufkayiss/api-gateway) | `8080` | `Java 21`, `Spring Boot 4.2.1`, `Spring Cloud Gateway 2026.0.1`, `Redis`, `Resilience4j`<br>Tek giriş noktası, JWT doğrulama, `X-User-Id` başlık enjeksiyonu, Rate Limiting ve Circuit Breaker. |
| **Core Domain API** | [`ecommerce-core-api`](https://github.com/yusufkayiss/ecommerce-core-api) | `8081` | `Java 21`, `Spring Boot 4.2.1`, `PostgreSQL`, `Redis`, `Elasticsearch`, `RabbitMQ`<br>Auth/RBAC, Katalog, Arama, Sepet, Transactional Outbox ve Saga Stok Orkestratörü. |
| **Notification Service** | [`notification-service`](https://github.com/yusufkayiss/notification-service) | `8082` | `Java 21`, `Spring Boot 4.2.1`, `RabbitMQ`, `Brave/Zipkin`<br>Sipariş olaylarını dinleyip bildirim loglama ve simüle e-posta akışı. |
| **Payment Service** | [`payment-service`](https://github.com/yusufkayiss/payment-service) | `8083` | `Java 21`, `Spring Boot 4.2.1`, `PostgreSQL`, `Flyway`, `RabbitMQ`<br>Idempotent ödeme işleme, Transactional Outbox ve Saga telafi (compensation) olayları. |

## Sistem Mimarisi

```mermaid
graph TD
    Client["İstemci / Frontend / Postman"] -->|"HTTP + Bearer JWT :8080"| Gateway["API Gateway :8080"]

    Gateway <-->|"Rate Limiting"| Redis[("Redis :6379")]
    Gateway -->|"Doğrulanmış İstek + X-User-Id"| CoreAPI["E-Commerce Core API :8081"]

    CoreAPI <-->|"Dağıtık Önbellek"| Redis
    CoreAPI -->|"OrderCreatedEvent Yayınlar"| Rabbit["RabbitMQ :5672"]
    CoreAPI -->|"ACID Tx & Outbox"| DB[("PostgreSQL :5432")]
    CoreAPI <-->|"Tam Metin Arama & İndeksleme"| Elastic[("Elasticsearch :9200")]

    Rabbit -->|"AMQP Tüketimi"| Payment["Payment Service :8083"]
    Rabbit -->|"AMQP Tüketimi"| Notif["Notification Service :8082"]
    Payment -->|"PaymentCompleted / PaymentFailed"| Rabbit
    Rabbit -->|"Saga Telafi / Sipariş Güncelleme"| CoreAPI
```

## Öne Çıkan Mimari Özellikler

- **Merkezi Gateway Güvenliği:** JWT doğrulamasını ağ geçidi katmanında yapar, sahte `X-User-Id` başlıklarını temizler, Redis tabanlı hız sınırlama (Rate Limiting) ve Resilience4j Circuit Breaker uygular.
- **Transactional Outbox & Olay Güdümlü Saga:** Sipariş kaydı ile alan olaylarını PostgreSQL üzerinde tek bir ACID transaction içinde yazarak veri tutarsızlığını önler; asenkron ödeme (`payment-service`) ve başarısız işlemlerde otomatik stok geri alma (Saga compensation) akışını yönetir.
- **Yüksek Hızlı Katalog Arama & Önbellekleme:** Düşük gecikmeli ürün sorguları için **Elasticsearch** indeksleme, **Redis** dağıtık önbellek ve **Resilience4j** fallback mekanizmalarını birleştirir.
- **Rol Tabanlı Yetkilendirme (RBAC):** Katalog, stok ve sipariş yönetimi uçlarında `USER` ve `ADMIN` yetkilerini birbirinden ayırır.
- **Uçtan Uca Gözlemlenebilirlik & Otomatik Test:** Dağıtık izleme (distributed tracing) bağlam aktarımı, Prometheus Actuator metrikleri ve CI hattında **Testcontainers** entegrasyon testlerini destekler.
- **Merkezi Hata Yönetimi:** `@RestControllerAdvice` ile tüm istisnaları standartlaştırılmış JSON hata yanıtlarına dönüştürür.

### Dağıtık İzleme (Zipkin)

Tek bir W3C trace ID (`6b2e22f53efe6846b093ff42bd42ec37`, 17 span, toplam 1.332s asenkron süre) altında `POST /api/v1/orders` (`201 Created`) isteğinin `api-gateway`, Redis, `ecommerce-core-api`, transactional outbox relay'leri, RabbitMQ fan-out, `payment-service` ve `notification-service` boyunca uçtan uca izi.

![Sipariş Akışı Zipkin Dağıtık İzi](docs/images/zipkin-order-trace.png)

## API Dokümantasyonu & Endpoint'ler

Tüm istemci istekleri **API Gateway** (`http://localhost:8080`) üzerinden yönlendirilir. Doğrudan Core API dokümantasyonu ve yönetim panelleri:

- **Swagger UI:** `http://localhost:8081/swagger-ui.html`
- **OpenAPI Şeması:** `http://localhost:8081/v3/api-docs`
- **RabbitMQ Yönetim Paneli:** `http://localhost:15672` (`.env` içindeki `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD`; `.env.example` varsayılan kullanıcı adı `ecommerce_mq`)

| Alan | Endpoint | Açıklama | Yetki |
| :--- | :--- | :--- | :---: |
| **Auth** | `POST /api/v1/auth/register` | Yeni kullanıcı kaydı | Public |
| **Auth** | `POST /api/v1/auth/authenticate` | Giriş yapma ve JWT Token alımı | Public |
| **Katalog** | `GET /api/v1/categories` | Kategorileri listeleme | Public |
| **Katalog** | `POST /api/v1/categories` | Yeni kategori oluşturma | `ADMIN` |
| **Katalog** | `GET /api/v1/products` | Ürünleri listeleme ve arama | Public |
| **Katalog** | `GET /api/v1/products/{id}` | Ürün detayı ve güncel stok bilgisi | Public |
| **Katalog** | `POST /api/v1/products` | Yeni ürün oluşturma | `ADMIN` |
| **Katalog** | `POST /api/v1/products/reindex` | Tüm ürünleri Elasticsearch'e yeniden indeksleme | `ADMIN` |
| **Sepet** | `GET /api/v1/cart` | Aktif kullanıcı sepetini getirme | `USER` |
| **Sepet** | `POST /api/v1/cart/items` | Sepete ürün ekleme | `USER` |
| **Sepet** | `DELETE /api/v1/cart/items/{itemId}` | Sepetten ürün çıkarma | `USER` |
| **Sipariş** | `POST /api/v1/orders` | Aktif sepeti siparişe dönüştürme *(Saga & RabbitMQ Olayı Tetikler)* | `USER` |
| **Sipariş** | `GET /api/v1/orders` | Kullanıcı sipariş geçmişini listeleme | `USER` |
| **Sipariş** | `PATCH /api/v1/orders/{id}/status?status=COMPLETED` | Sipariş durumunu güncelleme | `ADMIN` |

## Kurulum Adımları (Docker Compose)

`compose.yaml` dosyası `api-gateway`, `ecommerce-core-api`, `notification-service` ve `payment-service` servislerini birlikte orkestre ettiği için bu dört repoyu aynı ana klasör altına klonlayın:

1. **Tüm mikroservis depolarını klonlayın:**
   ```bash
   mkdir ecommerce-platform && cd ecommerce-platform
   git clone [https://github.com/yusufkayiss/api-gateway.git](https://github.com/yusufkayiss/api-gateway.git)
   git clone [https://github.com/yusufkayiss/ecommerce-core-api.git](https://github.com/yusufkayiss/ecommerce-core-api.git)
   git clone [https://github.com/yusufkayiss/notification-service.git](https://github.com/yusufkayiss/notification-service.git)
   git clone [https://github.com/yusufkayiss/payment-service.git](https://github.com/yusufkayiss/payment-service.git)
   ```

2. **`.env` dosyasını oluşturun ve `CHANGE_ME_*` yer tutucularını değiştirin:**
   ```bash
   cd ecommerce-core-api
   cp .env.example .env
   ```
   `DB_PASSWORD`, `RABBITMQ_PASSWORD`, `GF_SECURITY_ADMIN_PASSWORD` (ör. `openssl rand -hex 12`) ve `JWT_SECRET_KEY` (en az 256-bit / 64 hex karakter, ör. `openssl rand -hex 32`) değerlerini güncelleyin. Windows PowerShell'de `Copy-Item .env.example .env` kullanabilirsiniz.

3. **Tüm sistemi Docker Compose ile ayağa kaldırın:**
   `BUILDX_BAKE_ENTITLEMENTS_FS=0`, Buildx Bake'in `../` altındaki kardeş build context'lerini okumasına izin verir.
   ```bash
   BUILDX_BAKE_ENTITLEMENTS_FS=0 docker compose up --build -d
   ```
   *(Windows PowerShell'de önce `$env:BUILDX_BAKE_ENTITLEMENTS_FS = "0"` çalıştırın, ardından `docker compose up --build -d` komutunu verin.)*

4. **Çalışan konteynerleri doğrulayın:**
   ```bash
   docker compose ps
   ```

### Elasticsearch Ürün İndeksini Yeniden Oluşturma (Reindex)

Temiz bir volume kurulumundan veya toplu veritabanı aktarımından sonra Elasticsearch ürün indeksini doldurmak için `ADMIN` JWT token ile şu isteği gönderin:

```bash
curl -X POST [http://127.0.0.1:8080/api/v1/products/reindex](http://127.0.0.1:8080/api/v1/products/reindex) \
  -H "Authorization: Bearer <ADMIN_JWT_TOKEN>"
```

### Sorun Giderme

**PostgreSQL kimlik doğrulama hatası (`28P01`):** Önceki bir çalıştırmadan sonra `.env` içindeki `DB_PASSWORD` değerini değiştirdiyseniz mevcut Postgres volume'u eski şifreyi tutmaya devam eder. Yerel volume'ları sıfırlayın *(mevcut yerel veritabanı verileri silinir)* ve sistemi yeniden başlatın:

```bash
docker compose down -v
docker compose up -d
```

## Hızlı Demo

Temiz bir klon üzerinden tüm mikroservis akışını (`api-gateway` -> `ecommerce-api` -> Outbox -> RabbitMQ -> `payment-service` -> `COMPLETED`) doğrulayın:

```bash
# 1. Kardeş servis repolarını aynı üst klasöre klonlayın
#    workspace/
#    ├── ecommerce-core-api/
#    ├── api-gateway/
#    ├── payment-service/
#    └── notification-service/
git clone [https://github.com/yusufkayiss/api-gateway.git](https://github.com/yusufkayiss/api-gateway.git) ../api-gateway
git clone [https://github.com/yusufkayiss/payment-service.git](https://github.com/yusufkayiss/payment-service.git) ../payment-service
git clone [https://github.com/yusufkayiss/notification-service.git](https://github.com/yusufkayiss/notification-service.git) ../notification-service

# 2. .env dosyasını oluşturun ve tüm CHANGE_ME_* yer tutucularını değiştirin
#    (JWT_SECRET_KEY en az 256-bit / 64 hex karakter olmalıdır, ör. openssl rand -hex 32;
#     DB, RabbitMQ ve Grafana şifreleri için openssl rand -hex 12 kullanabilirsiniz)
cp .env.example .env

# 3. Tüm servisleri derleyin ve ayağa kaldırın
#    (BUILDX_BAKE_ENTITLEMENTS_FS=0, Buildx Bake'in ../ altındaki kardeş build context'lerini okumasına izin verir)
BUILDX_BAKE_ENTITLEMENTS_FS=0 docker compose up --build -d

# 4. Demo kategori/ürünleri ekleyin ve Elasticsearch'ü yeniden indeksleyin
#    (gitignore'daki scripts/.demo-admin.env dosyasını oluşturur)
bash scripts/seed-demo.sh

# 5. Uçtan uca duman testini çalıştırın
bash scripts/smoke-test.sh
```

> **Notlar:** `api-gateway`, `/actuator/health` endpoint'ini `localhost`'a açılmayan iç `8084` portunda sunar; iki script de bu kontrolü `docker exec` üzerinden otomatik yapar. Windows PowerShell'de `Copy-Item .env.example .env` komutunu kullanın, `docker compose up --build -d` öncesinde `$env:BUILDX_BAKE_ENTITLEMENTS_FS = "0"` ayarını yapın ve `C:\WINDOWS\system32\bash.exe` WSL başlattığı için `bash` scriptlerini **Git Bash** ile çalıştırın (ör. `& "C:\Program Files\Git\bin\bash.exe" scripts/seed-demo.sh`). Adım adım elle denemek için [`requests/demo-flow.http`](requests/demo-flow.http) dosyasını VS Code REST Client veya IntelliJ HTTP Client ile açabilirsiniz.

![Uçtan uca demo](docs/images/demo.png)
![Swagger UI Demo](docs/images/demo.gif)

## Performans, Yük & Stres Testleri (k6 + Kubernetes HPA)

Kubernetes ortamında (`100` indekslenmiş ürün, HPA `1→4`) eşzamanlı trafik altında throughput, gecikme (latency), rate-limiting ve darboğaz analizleri tamamlanmıştır:

- **Yük Testi (50 VU — %80 Okuma / %20 Sepet & Sipariş):** `11.030` istek (`122.07 req/s`), **`%0.00` hata oranı**, `p(95) = 198.38 ms`, `p(99) = 325.90 ms`.
- **Cluster İçi Stres Testi (150 VU — 2 dk):** `38.863` istek (**`323.68 req/s`**), **`%0.00` hata oranı**, `p(95) = 713.27 ms` (`4/4` HPA replikası, `%400 / %50` CPU).
- **API Gateway Rate-Limiting:** Ani burst trafiğinde Redis tabanlı koruma doğrulandı (`45× 200 OK`, `13× 429 Too Many Requests`, `0× 5xx`).
- **Detaylı Benchmark ve Darboğaz Kök Neden Raporu:** [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md).

## Bilinen Sınırlamalar

- **Simüle Ödeme Akışı (Canlı PSP Yok):** Gerçek bir ödeme kuruluşu üzerinden tahsilat akışı entegre değildir. `ecommerce-core-api` içindeki dahili simülatör Docker Compose ortamında kapatılmıştır (`PAYMENTS_SIMULATOR_ENABLED=false`) ve ödemeler `payment-service` tarafından işlenir; webhook uçları ise HMAC-SHA256 sandbox doğrulaması (Stripe/iyzico) için yapılandırılmıştır.
- **Webhook Akışında Outbox Kullanılmaması:** `PaymentWebhookProcessorService`, `outbox_events` (`FOR UPDATE SKIP LOCKED`) tablosu yerine Redis idempotency kilidi (`webhook:processed:<provider>:<eventId>`, 2 dk `PROCESSING` TTL ardından 24 sa `PROCESSED` TTL) kullanarak doğrudan RabbitMQ'ya yayın yapar. Yayın sonrası Redis `PROCESSED` yazımından önce oluşabilecek bir hata dar bir tekrar işleme penceresi bırakır.
- **Simetrik JWT Anahtarı:** `ecommerce-core-api` (`JwtService`) ve `api-gateway` (`JwtUtil`), asimetrik anahtar çifti (`RS256` / JWKS) yerine ortak bir simetrik HMAC gizli anahtarını (`JWT_SECRET_KEY`) paylaşır.
- **Core API `/actuator/prometheus` İzolasyonu:** `api-gateway` Prometheus'u ayrı `8084` yönetim portunda ve `ActuatorSecurityWebFilter` ile izole ederken, `ecommerce-core-api` tarafında `/actuator/prometheus` `SecurityConfig` içinde `permitAll()` olarak tanımlıdır ve güvenliği iç ağ izolasyonu ile `compose.yaml` içindeki `127.0.0.1:8081:8080` bağlamasına dayanır.
- **Compose Yerel Geliştirme Varsayılanları:** `compose.yaml` içindeki tüm dışa açık host portları `127.0.0.1` adresine bağlanmıştır. Redis şifresiz çalışır ve Elasticsearch tek node üzerinde `xpack.security.enabled=false` ile ayağa kalkar (atanmamış 1 replica shard nedeniyle `/actuator/health` çıktısı `yellow` döner). Bu ayarlar yalnızca yerel geliştirme içindir; doğrudan dış ağa açılmamalıdır.
- **Tek Replikalı Yerel Kurulum:** Docker Compose kurulumu servis başına tek replika çalıştırır. Yatay ölçekleme (`1→4` HPA) ayrı olarak Kubernetes üzerinde test edilmiştir (bkz. [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md)).