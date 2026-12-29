# E-Commerce Microservices Platform & Core API (`ecommerce-core-api`)

**Language:** English | [Türkçe](README.tr.md)

[![Enterprise CI Pipeline](https://github.com/yusufkayiss/ecommerce-core-api/actions/workflows/ci.yml/badge.svg)](https://github.com/yusufkayiss/ecommerce-core-api/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange?logo=openjdk)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.1-brightgreen?logo=springboot)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791?logo=postgresql&logoColor=white)
![Elasticsearch](https://img.shields.io/badge/Elasticsearch-9.5.7-005571?logo=elasticsearch&logoColor=white)
![RabbitMQ](https://img.shields.io/badge/RabbitMQ-Topic%20%26%20DLX-FF6600?logo=rabbitmq)
![Kubernetes](https://img.shields.io/badge/Kubernetes-HPA%20Ready-326CE5?logo=kubernetes&logoColor=white)

Event-driven e-commerce backend platform built with **Spring Boot**, **Spring Cloud Gateway**, **PostgreSQL**, **Redis**, **Elasticsearch**, **RabbitMQ**, and **Kubernetes**.

## Overview

A distributed, event-driven backend architecture designed for modern e-commerce systems. This repository hosts the **Core Domain API** (Authentication/RBAC, Catalog, Elasticsearch Search, Cart, Order & Saga Inventory Orchestration) alongside the root **Docker Compose** and **Kubernetes** configurations connecting the API Gateway, Notification Service, and Payment Service.

## Microservices Ecosystem

| Service | Repository | Port | Stack & Responsibility |
| :--- | :--- | :---: | :--- |
| **API Gateway** | [`api-gateway`](https://github.com/yusufkayiss/api-gateway) | `8080` | `Java 21`, `Spring Boot 4.2.1`, `Spring Cloud Gateway 2026.0.1`, `Redis`, `Resilience4j`<br>Central entry point, JWT validation, `X-User-Id` header injection, Rate Limiting & Circuit Breaker. |
| **Core Domain API** | [`ecommerce-core-api`](https://github.com/yusufkayiss/ecommerce-core-api) | `8081` | `Java 21`, `Spring Boot 4.2.1`, `PostgreSQL`, `Redis`, `Elasticsearch`, `RabbitMQ`<br>Auth/RBAC, Catalog, Search, Cart, Transactional Outbox & Saga Inventory Orchestrator. |
| **Notification Service** | [`notification-service`](https://github.com/yusufkayiss/notification-service) | `8082` | `Java 21`, `Spring Boot 4.2.1`, `RabbitMQ`, `Brave/Zipkin`<br>Asynchronous consumer listening to order events for notification logging and simulated email dispatch. |
| **Payment Service** | [`payment-service`](https://github.com/yusufkayiss/payment-service) | `8083` | `Java 21`, `Spring Boot 4.2.1`, `PostgreSQL`, `Flyway`, `RabbitMQ`<br>Idempotent payment processing, Transactional Outbox & Saga compensation events. |

## System Architecture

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

## Architectural Highlights

- **Centralized Edge Security (API Gateway):** Validates JWT tokens at the gateway level, strips spoofed `X-User-Id` headers, enforces Redis-backed rate limiting, and provides Resilience4j circuit breaking.
- **Transactional Outbox & Event-Driven Saga:** Eliminates dual-write inconsistencies by persisting order state and domain events atomically in PostgreSQL, orchestrating asynchronous payment execution (`payment-service`) and automatic stock rollback compensation on failure.
- **High-Speed Catalog Search & Caching:** Combines **Elasticsearch** indexing with **Redis** distributed caching and **Resilience4j** fallbacks for low-latency product discovery.
- **Role-Based Access Control (RBAC):** Fine-grained authorization separating `USER` and `ADMIN` operations across catalog, inventory, and order management.
- **End-to-End Observability & Automated Testing:** Supports distributed tracing context propagation, Prometheus Actuator metrics, and integration verification via **Testcontainers** in CI.
- **Global Exception Handling:** Centralized `@RestControllerAdvice` mapping domain and validation errors into standardized JSON responses.

### Distributed Tracing (Zipkin)

End-to-end trace of `POST /api/v1/orders` (`201 Created`) spanning `api-gateway`, Redis, `ecommerce-core-api`, transactional outbox relays, RabbitMQ fan-out, `payment-service`, and `notification-service` under a single W3C trace ID (`6b2e22f53efe6846b093ff42bd42ec37`, 17 spans, 1.332s total asynchronous duration).

![Zipkin Distributed Trace for Order Flow](docs/images/zipkin-order-trace.png)

## API Documentation & Endpoints

All client requests are routed through the **API Gateway** at `http://localhost:8080`. Direct Core API documentation and infrastructure consoles:

- **Swagger UI:** `http://localhost:8081/swagger-ui.html`
- **OpenAPI Spec:** `http://localhost:8081/v3/api-docs`
- **RabbitMQ Management UI:** `http://localhost:15672` (credentials from `.env`: `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD`; default username in `.env.example` is `ecommerce_mq`)

| Domain | Endpoint | Description | Role |
| :--- | :--- | :--- | :---: |
| **Auth** | `POST /api/v1/auth/register` | Register a new user | Public |
| **Auth** | `POST /api/v1/auth/authenticate` | Authenticate and retrieve JWT token | Public |
| **Catalog** | `GET /api/v1/categories` | List all categories | Public |
| **Catalog** | `POST /api/v1/categories` | Create a new category | `ADMIN` |
| **Catalog** | `GET /api/v1/products` | List and search products | Public |
| **Catalog** | `GET /api/v1/products/{id}` | Get product details and stock | Public |
| **Catalog** | `POST /api/v1/products` | Create a new product | `ADMIN` |
| **Catalog** | `POST /api/v1/products/reindex` | Reindex all products into Elasticsearch | `ADMIN` |
| **Cart** | `GET /api/v1/cart` | Fetch authenticated user's active cart | `USER` |
| **Cart** | `POST /api/v1/cart/items` | Add item to cart | `USER` |
| **Cart** | `DELETE /api/v1/cart/items/{itemId}` | Remove item from cart | `USER` |
| **Orders** | `POST /api/v1/orders` | Convert active cart into an order *(Triggers Saga & RabbitMQ Event)* | `USER` |
| **Orders** | `GET /api/v1/orders` | Fetch user order history | `USER` |
| **Orders** | `PATCH /api/v1/orders/{id}/status?status=COMPLETED` | Update order status | `ADMIN` |

## Getting Started (Docker Compose)

> Note: In Docker Compose, payments are handled by `payment-service` (built-in simulator is disabled via `PAYMENTS_SIMULATOR_ENABLED=false`).

Because `compose.yaml` orchestrates `api-gateway`, `ecommerce-core-api`, `notification-service`, and `payment-service`, clone these four repositories into the same parent directory:

1. **Clone all microservice repositories:**
   ```bash
   mkdir ecommerce-platform && cd ecommerce-platform
   git clone [https://github.com/yusufkayiss/api-gateway.git](https://github.com/yusufkayiss/api-gateway.git)
   git clone [https://github.com/yusufkayiss/ecommerce-core-api.git](https://github.com/yusufkayiss/ecommerce-core-api.git)
   git clone [https://github.com/yusufkayiss/notification-service.git](https://github.com/yusufkayiss/notification-service.git)
   git clone [https://github.com/yusufkayiss/payment-service.git](https://github.com/yusufkayiss/payment-service.git)
   ```

2. **Create `.env` and replace all `CHANGE_ME_*` placeholders:**
   ```bash
   cd ecommerce-core-api
   cp .env.example .env
   ```
   Update `DB_PASSWORD`, `RABBITMQ_PASSWORD`, `GF_SECURITY_ADMIN_PASSWORD` (e.g., `openssl rand -hex 12`), and `JWT_SECRET_KEY` (at least 256-bit / 64 hex chars, e.g., `openssl rand -hex 32`). On Windows PowerShell, use `Copy-Item .env.example .env`.

3. **Start the entire stack via Docker Compose:**
   `BUILDX_BAKE_ENTITLEMENTS_FS=0` lets Buildx Bake read sibling `../` build contexts.
   ```bash
   BUILDX_BAKE_ENTITLEMENTS_FS=0 docker compose up --build -d
   ```
   *(On Windows PowerShell, run `$env:BUILDX_BAKE_ENTITLEMENTS_FS = "0"` first, then `docker compose up --build -d`.)*

4. **Verify running containers:**
   ```bash
   docker compose ps
   ```

### Reindexing Elasticsearch Products

After a fresh volume setup or bulk database import, populate the Elasticsearch product index using an `ADMIN` JWT token:

```bash
curl -X POST [http://127.0.0.1:8080/api/v1/products/reindex](http://127.0.0.1:8080/api/v1/products/reindex) \
  -H "Authorization: Bearer <ADMIN_JWT_TOKEN>"
```

### Troubleshooting

**PostgreSQL authentication failed (`28P01`):** If you change `DB_PASSWORD` in `.env` after a previous run, the existing Postgres volume still keeps the old password. Reset the local volumes *(this deletes existing local database data)* and start the stack again:

```bash
docker compose down -v
docker compose up -d
```

## Quick Demo

Verify the full microservices flow (`api-gateway` -> `ecommerce-api` -> Outbox -> RabbitMQ -> `payment-service` -> `COMPLETED`) from a clean clone:

```bash
# 1. Clone the sibling services into the same parent directory
#    workspace/
#    ├── ecommerce-core-api/
#    ├── api-gateway/
#    ├── payment-service/
#    └── notification-service/
git clone [https://github.com/yusufkayiss/api-gateway.git](https://github.com/yusufkayiss/api-gateway.git) ../api-gateway
git clone [https://github.com/yusufkayiss/payment-service.git](https://github.com/yusufkayiss/payment-service.git) ../payment-service
git clone [https://github.com/yusufkayiss/notification-service.git](https://github.com/yusufkayiss/notification-service.git) ../notification-service

# 2. Create .env and replace all CHANGE_ME_* placeholders
#    (JWT_SECRET_KEY must be >= 256-bit / 64 hex chars, e.g. openssl rand -hex 32;
#     use openssl rand -hex 12 for the DB, RabbitMQ, and Grafana passwords)
cp .env.example .env

# 3. Build and start the full stack
#    (BUILDX_BAKE_ENTITLEMENTS_FS=0 lets Buildx Bake read sibling ../ build contexts)
BUILDX_BAKE_ENTITLEMENTS_FS=0 docker compose up --build -d

# 4. Seed demo categories, products, and reindex Elasticsearch
#    (creates a gitignored scripts/.demo-admin.env file)
bash scripts/seed-demo.sh

# 5. Run the end-to-end smoke test
bash scripts/smoke-test.sh
```

> **Notes:** `api-gateway` serves `/actuator/health` on internal port `8084` (not published to `localhost`); both scripts check it automatically via `docker exec`. On Windows PowerShell, use `Copy-Item .env.example .env`, set `$env:BUILDX_BAKE_ENTITLEMENTS_FS = "0"` before running `docker compose up --build -d`, and run `bash` commands in **Git Bash** (e.g., `& "C:\Program Files\Git\bin\bash.exe" scripts/seed-demo.sh`) because `C:\WINDOWS\system32\bash.exe` launches WSL. For step-by-step manual requests, open [`requests/demo-flow.http`](requests/demo-flow.http) in VS Code REST Client or IntelliJ HTTP Client.

![End-to-end demo](docs/images/demo.png)
![Swagger UI Demo](docs/images/demo.gif)

## Performance & Load Testing (k6 + Kubernetes HPA)

Validated end-to-end throughput, latency SLAs, rate-limiting, and autoscaling under concurrent load on Kubernetes (`100` indexed products, HPA `1→4`):

- **Load Test (50 VUs — 80% Browse / 20% Checkout):** `11,030` requests (`122.07 req/s`), **`0.00%` error rate**, `p(95) = 198.38 ms`, `p(99) = 325.90 ms`.
- **In-Cluster Stress Test (150 VUs — 2m):** `38,863` requests (**`323.68 req/s`**), **`0.00%` error rate**, `p(95) = 713.27 ms` across `4/4` HPA replicas (`400% / 50%` CPU).
- **API Gateway Rate-Limiting:** Burst test verified Redis-backed protection (`45× 200 OK`, `13× 429 Too Many Requests`, `0× 5xx`).
- **Full Benchmark & Bottleneck Root-Cause Report:** See [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md).

## Known Limitations

- **Simulated Payment Flow (No Live PSP):** No live payment processor charge flow is integrated. The built-in simulator in `ecommerce-core-api` is disabled in Docker Compose (`PAYMENTS_SIMULATOR_ENABLED=false`) in favor of `payment-service`, and webhook endpoints are configured for HMAC-SHA256 sandbox verification (Stripe/iyzico).
- **Webhook Publishing Without Outbox:** `PaymentWebhookProcessorService` uses a Redis idempotency lock (`webhook:processed:<provider>:<eventId>`, 2m `PROCESSING` TTL followed by a 24h `PROCESSED` TTL) and publishes directly to RabbitMQ instead of using the `outbox_events` table (`FOR UPDATE SKIP LOCKED`). A failure between the broker publish and the Redis `PROCESSED` write leaves a narrow duplicate-processing window.
- **Symmetric JWT Signing Key:** `ecommerce-core-api` (`JwtService`) and `api-gateway` (`JwtUtil`) share a symmetric HMAC secret (`JWT_SECRET_KEY`) rather than asymmetric keys (`RS256` / JWKS).
- **Core API `/actuator/prometheus` Relies on Isolation:** Unlike `api-gateway` (which isolates Prometheus on management port `8084` via `ActuatorSecurityWebFilter`), `ecommerce-core-api` lists `/actuator/prometheus` as `permitAll()` in `SecurityConfig` and relies on network isolation and `127.0.0.1:8081:8080` host binding in `compose.yaml`.
- **Local Development Defaults in Compose:** All published host ports in `compose.yaml` bind to `127.0.0.1`, Redis runs without authentication, and Elasticsearch runs as a single node with `xpack.security.enabled=false` (so `/actuator/health` reports `yellow` due to 1 unassigned replica shard). These settings are strictly for local development, not direct public exposure.
- **Single-Instance Compose Setup:** The Docker Compose stack runs a single replica per service. Horizontal autoscaling (`1→4` HPA) is tested separately on Kubernetes (see [`load-tests/BENCHMARK_REPORT.md`](load-tests/BENCHMARK_REPORT.md)).