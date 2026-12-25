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
- **RabbitMQ Yönetim Paneli:** `http://localhost:15672` (`guest` / `guest`)

| Alan | Endpoint | Açıklama | Yetki |
| :--- | :--- | :--- | :---: |
| **Auth** | `POST /api/v1/auth/register` | Yeni kullanıcı kaydı | Public |
| **Auth** | `POST /api/v1/auth/authenticate` | Giriş yapma ve JWT Token alımı | Public |
| **Katalog** | `GET /api/v1/categories` | Kategorileri listeleme | Public |
| **Katalog** | `POST /api/v1/categories` | Yeni kategori oluşturma | `ADMIN` |
| **Katalog** | `GET /api/v1/products` | Ürünleri listeleme ve arama | Public |
| **Katalog** | `GET /api/v1/products/{id}` | Ürün detayı ve güncel stok bilgisi | Public |
| **Katalog** | `POST /api/v1/products` | Yeni ürün oluşturma | `ADMIN` |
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
   git clone https://github.com/yusufkayiss/api-gateway.git
   git clone https://github.com/yusufkayiss/ecommerce-core-api.git
   git clone https://github.com/yusufkayiss/notification-service.git
   git clone https://github.com/yusufkayiss/payment-service.git
   ```

2. **Tüm sistemi Docker Compose ile ayağa kaldırın:**
   ```bash
   cd ecommerce-core-api
   docker compose up --build -d
   ```

3. **Çalışan konteynerleri doğrulayın:**
   ```bash
   docker compose ps
   ```

## Performans, Yük & Stres Testleri (k6 + Kubernetes HPA)

Kubernetes ortamında (`100` indekslenmiş ürün, HPA `1→4`) eşzamanlı trafik altında throughput, gecikme (latency), rate-limiting ve darboğaz analizleri tamamlanmıştır:

- **Yük Testi (50 VU — %80 Okuma / %20 Sepet & Sipariş):** `11.030` istek (`122.07 req/s`), **`%0.00` hata oranı**, `p(95) = 198.38 ms`, `p(99) = 325.90 ms`.
- **Cluster İçi Stres Testi (150 VU — 2 dk):** `38.863` istek (**`323.68 req/s`**), **`%0.00` hata oranı**, `p(95) = 713.27 ms` (`4/4` HPA replikası, `%400 / %50` CPU).
- **API Gateway Rate-Limiting:** Ani burst trafiğinde Redis tabanlı koruma doğrulandı (`45× 200 OK`, `13× 429 Too Many Requests`, `0× 5xx`).
- **Detaylı Benchmark ve Darboğaz Kök Neden Raporu:** [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md).
