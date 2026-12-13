# E-Commerce Microservices Platform & Core API (`ecommerce-core-api`)

[![Enterprise CI Pipeline](https://github.com/yusufkayiss/ecommerce-core-api/actions/workflows/ci.yml/badge.svg)](https://github.com/yusufkayiss/ecommerce-core-api/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-17-orange?logo=openjdk)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2-brightgreen?logo=springboot)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791?logo=postgresql&logoColor=white)
![Elasticsearch](https://img.shields.io/badge/Elasticsearch-8.x-005571?logo=elasticsearch&logoColor=white)
![RabbitMQ](https://img.shields.io/badge/RabbitMQ-Topic%20%26%20DLX-FF6600?logo=rabbitmq)
![Kubernetes](https://img.shields.io/badge/Kubernetes-HPA%20Ready-326CE5?logo=kubernetes&logoColor=white)

Production-ready, event-driven e-commerce backend platform built with **Spring Boot**, **Spring Cloud Gateway**, **PostgreSQL**, **Redis**, **Elasticsearch**, **RabbitMQ**, and **Kubernetes**.

---

## English

### Overview

A distributed, scalable, and enterprise-grade backend architecture designed for modern e-commerce systems. This repository hosts the **Core Domain API** (Authentication/RBAC, Catalog, Elasticsearch Search, Cart, Order & Saga Inventory Orchestration) alongside the root **Docker Compose** and **Kubernetes** configurations connecting the API Gateway, Payment Service, and Notification Service.

### Microservices Ecosystem

| Service & Port | Repository | Stack | Responsibility |
| :--- | :--- | :--- | :--- |
| **API Gateway** (`:8080`) | [`api-gateway`](https://github.com/yusufkayiss/api-gateway) | `Java 21`, `Spring Cloud Gateway`, `Redis`, `Resilience4j` | Central entry point, JWT validation, `X-User-Id` header injection, Rate Limiting & Circuit Breaker |
| **Core Domain API** (`:8081`) | **`ecommerce-core-api`** *(this repo)* | `Java 17`, `Spring Boot 3.2`, `PostgreSQL`, `Redis`, `Elasticsearch`, `RabbitMQ` | Auth/RBAC, Catalog, Search, Cart, Transactional Outbox & Saga Inventory Orchestrator |
| **Payment Service** (`:8083`) | [`payment-service`](https://github.com/yusufkayiss/payment-service) | `Java 21`, `Spring Boot 3.2`, `PostgreSQL`, `Flyway`, `RabbitMQ`, `Redis` | Idempotent payment processing, Transactional Outbox & Saga compensation events |
| **Notification Service** (`:8082`) | [`notification-service`](https://github.com/yusufkayiss/notification-service) | `Java 21`, `Spring Boot 4.x`, `RabbitMQ`, `Brave/Zipkin` | Asynchronous consumer listening to order/payment events for customer notifications |

### System Architecture

```mermaid
graph TD
    Client["Client / Frontend / Postman"] -->|"HTTP + Bearer JWT :8080"| Gateway["API Gateway :8080"]

    Gateway <-->|"Rate Limiting"| Redis[("Redis :6379")]
    Gateway -->|"Validated Request + X-User-Id"| CoreAPI["E-Commerce Core API :8081"]

    CoreAPI <-->|"Distributed Cache"| Redis
    CoreAPI -->|"Publish OrderCreatedEvent"| Rabbit["RabbitMQ :5672"]
    CoreAPI -->|"ACID Tx & Outbox"| DB[("PostgreSQL :5432")]
    CoreAPI <-->|"Full-Text Search & Indexing"| Elastic[("Elasticsearch :9200")]

    Rabbit -->|"AMQP Consume"| Payment["Payment Service :8083"]
    Rabbit -->|"AMQP Consume"| Notif["Notification Service :8082"]
    Payment -->|"PaymentCompleted / PaymentFailed"| Rabbit
    Rabbit -->|"Saga Compensation / Order Update"| CoreAPI
```

### Architectural Highlights

- **Centralized Edge Security (API Gateway):** Validates JWT tokens at the gateway level, strips spoofed `X-User-Id` headers, enforces Redis-backed rate limiting, and provides Resilience4j circuit breaking.
- **Transactional Outbox & Event-Driven Saga:** Eliminates dual-write inconsistencies by persisting order state and domain events atomically in PostgreSQL, orchestrating asynchronous payment execution (`payment-service`) and automatic stock rollback compensation on failure.
- **High-Speed Catalog Search & Caching:** Combines **Elasticsearch** indexing with **Redis** distributed caching and **Resilience4j** fallbacks for low-latency product discovery.
- **Role-Based Access Control (RBAC):** Fine-grained authorization separating `USER` and `ADMIN` operations across catalog, inventory, and order management.
- **End-to-End Observability & Automated Testing:** Supports distributed tracing context propagation, Prometheus Actuator metrics, and integration verification via **Testcontainers** in CI.
- **Global Exception Handling:** Centralized `@RestControllerAdvice` mapping domain and validation errors into standardized JSON responses.

### API Documentation & Endpoints

All client requests are routed through the **API Gateway** at `http://localhost:8080`. Direct Core API documentation and infrastructure consoles:

- **Swagger UI:** `http://localhost:8081/swagger-ui.html`
- **OpenAPI Spec:** `http://localhost:8081/v3/api-docs`
- **RabbitMQ Management UI:** `http://localhost:15672` (`guest` / `guest`)

| Domain | Endpoint | Description | Role |
| :--- | :--- | :--- | :---: |
| **Auth** | `POST /api/v1/auth/register` | Register a new user | Public |
| **Auth** | `POST /api/v1/auth/authenticate` | Authenticate and retrieve JWT token | Public |
| **Catalog** | `GET /api/v1/categories` | List all categories | Public |
| **Catalog** | `POST /api/v1/categories` | Create a new category | `ADMIN` |
| **Catalog** | `GET /api/v1/products` | List and search products | Public |
| **Catalog** | `GET /api/v1/products/{id}` | Get product details and stock | Public |
| **Catalog** | `POST /api/v1/products` | Create a new product | `ADMIN` |
| **Cart** | `GET /api/v1/cart` | Fetch authenticated user's active cart | `USER` |
| **Cart** | `POST /api/v1/cart/items` | Add item to cart | `USER` |
| **Cart** | `DELETE /api/v1/cart/items/{itemId}` | Remove item from cart | `USER` |
| **Orders** | `POST /api/v1/orders` | Convert active cart into an order *(Triggers Saga & RabbitMQ Event)* | `USER` |
| **Orders** | `GET /api/v1/orders` | Fetch user order history | `USER` |
| **Orders** | `PATCH /api/v1/orders/{id}/status?status=COMPLETED` | Update order status | `ADMIN` |

### Getting Started (Docker Compose)

Because `compose.yaml` orchestrates the microservices ecosystem together, clone all four repositories into the same parent directory:

1. **Clone all microservice repositories:**
   ```bash
   mkdir ecommerce-platform && cd ecommerce-platform
   git clone [https://github.com/yusufkayiss/api-gateway.git](https://github.com/yusufkayiss/api-gateway.git)
   git clone [https://github.com/yusufkayiss/ecommerce-core-api.git](https://github.com/yusufkayiss/ecommerce-core-api.git)
   git clone [https://github.com/yusufkayiss/payment-service.git](https://github.com/yusufkayiss/payment-service.git)
   git clone [https://github.com/yusufkayiss/notification-service.git](https://github.com/yusufkayiss/notification-service.git)
   ```

2. **Start the entire stack via Docker Compose:**
   ```bash
   cd ecommerce-core-api
   docker compose up --build -d
   ```

3. **Verify running containers:**
   ```bash
   docker compose ps
   ```

### Performance & Load Testing (k6 + Kubernetes HPA)

Validated end-to-end throughput, latency SLAs, rate-limiting, and autoscaling under concurrent load on Kubernetes (`100` indexed products, HPA `1→4`):

- **Load Test (50 VUs — 80% Browse / 20% Checkout):** `11,030` requests (`122.07 req/s`), **`0.00%` error rate**, `p(95) = 198.38 ms`, `p(99) = 325.90 ms`.
- **In-Cluster Stress Test (150 VUs — 2m):** `38,863` requests (**`323.68 req/s`**), **`0.00%` error rate**, `p(95) = 713.27 ms` across `4/4` HPA replicas (`400% / 50%` CPU).
- **API Gateway Rate-Limiting:** Burst test verified Redis-backed protection (`45× 200 OK`, `13× 429 Too Many Requests`, `0× 5xx`).
- **Full Benchmark & Bottleneck Root-Cause Report:** See [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md).

---

## Türkçe

### Genel Bakış

Modern e-ticaret sistemleri için tasarlanmış; dağıtık, ölçeklenebilir ve olay güdümlü (event-driven) mikroservis backend platformu. Bu depo, temel iş kurallarını barındıran **Core Domain API** servisini (Kimlik Doğrulama/RBAC, Katalog, Elasticsearch Arama, Sepet, Sipariş ve Saga Stok Orkestrasyonu) ve tüm altyapıyı ayağa kaldıran **Docker Compose** / **Kubernetes** yapılandırmalarını içerir.

### Mikroservis Ekosistemi

| Servis & Port | GitHub Deposu | Teknoloji Yığını | Sorumluluk |
| :--- | :--- | :--- | :--- |
| **API Gateway** (`:8080`) | [`api-gateway`](https://github.com/yusufkayiss/api-gateway) | `Java 21`, `Spring Cloud Gateway`, `Redis`, `Resilience4j` | Tek giriş noktası, JWT doğrulama, `X-User-Id` başlık enjeksiyonu, Rate Limiting ve Circuit Breaker |
| **Core Domain API** (`:8081`) | **`ecommerce-core-api`** *(bu repo)* | `Java 17`, `Spring Boot 3.2`, `PostgreSQL`, `Redis`, `Elasticsearch`, `RabbitMQ` | Auth/RBAC, Katalog, Arama, Sepet, Transactional Outbox ve Saga Stok Orkestratörü |
| **Payment Service** (`:8083`) | [`payment-service`](https://github.com/yusufkayiss/payment-service) | `Java 21`, `Spring Boot 3.2`, `PostgreSQL`, `Flyway`, `RabbitMQ`, `Redis` | Idempotent ödeme işleme, Transactional Outbox ve Saga telafi (compensation) olayları |
| **Notification Service** (`:8082`) | [`notification-service`](https://github.com/yusufkayiss/notification-service) | `Java 21`, `Spring Boot 4.x`, `RabbitMQ`, `Brave/Zipkin` | RabbitMQ üzerinden sipariş/ödeme olaylarını dinleyip asenkron bildirim işleme |

### Sistem Mimarisi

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

### Öne Çıkan Mimari Özellikler

- **Merkezi Gateway Güvenliği:** JWT doğrulamasını ağ geçidi katmanında yapar, sahte `X-User-Id` başlıklarını temizler, Redis tabanlı hız sınırlama (Rate Limiting) ve Resilience4j Circuit Breaker uygular.
- **Transactional Outbox & Olay Güdümlü Saga:** Sipariş kaydı ile alan olaylarını PostgreSQL üzerinde tek bir ACID transaction içinde yazarak veri tutarsızlığını önler; asenkron ödeme (`payment-service`) ve başarısız işlemlerde otomatik stok geri alma (Saga compensation) akışını yönetir.
- **Yüksek Hızlı Katalog Arama & Önbellekleme:** Düşük gecikmeli ürün sorguları için **Elasticsearch** indeksleme, **Redis** dağıtık önbellek ve **Resilience4j** fallback mekanizmalarını birleştirir.
- **Rol Tabanlı Yetkilendirme (RBAC):** Katalog, stok ve sipariş yönetimi uçlarında `USER` ve `ADMIN` yetkilerini birbirinden ayırır.
- **Uçtan Uca Gözlemlenebilirlik & Otomatik Test:** Dağıtık izleme (distributed tracing) bağlam aktarımı, Prometheus Actuator metrikleri ve CI hattında **Testcontainers** entegrasyon testlerini destekler.
- **Merkezi Hata Yönetimi:** `@RestControllerAdvice` ile tüm istisnaları standartlaştırılmış JSON hata yanıtlarına dönüştürür.

### API Dokümantasyonu & Endpoint'ler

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

### Kurulum Adımları (Docker Compose)

`compose.yaml` dosyası mikroservis ekosistemini birlikte orkestre ettiği için dört repoyu da aynı ana klasör altına klonlayın:

1. **Tüm mikroservis depolarını klonlayın:**
   ```bash
   mkdir ecommerce-platform && cd ecommerce-platform
   git clone [https://github.com/yusufkayiss/api-gateway.git](https://github.com/yusufkayiss/api-gateway.git)
   git clone [https://github.com/yusufkayiss/ecommerce-core-api.git](https://github.com/yusufkayiss/ecommerce-core-api.git)
   git clone [https://github.com/yusufkayiss/payment-service.git](https://github.com/yusufkayiss/payment-service.git)
   git clone [https://github.com/yusufkayiss/notification-service.git](https://github.com/yusufkayiss/notification-service.git)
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

### Performans, Yük & Stres Testleri (k6 + Kubernetes HPA)

Kubernetes ortamında (`100` indekslenmiş ürün, HPA `1→4`) eşzamanlı trafik altında throughput, gecikme (latency), rate-limiting ve darboğaz analizleri tamamlanmıştır:

- **Yük Testi (50 VU — %80 Okuma / %20 Sepet & Sipariş):** `11.030` istek (`122.07 req/s`), **`%0.00` hata oranı**, `p(95) = 198.38 ms`, `p(99) = 325.90 ms`.
- **Cluster İçi Stres Testi (150 VU — 2 dk):** `38.863` istek (**`323.68 req/s`**), **`%0.00` hata oranı**, `p(95) = 713.27 ms` (`4/4` HPA replikası, `%400 / %50` CPU).
- **API Gateway Rate-Limiting:** Ani burst trafiğinde Redis tabanlı koruma doğrulandı (`45× 200 OK`, `13× 429 Too Many Requests`, `0× 5xx`).
- **Detaylı Benchmark ve Darboğaz Kök Neden Raporu:** [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md).
