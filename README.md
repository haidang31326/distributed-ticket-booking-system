# EventTick Pro — Distributed Ticket Booking System

EventTick Pro is a distributed event ticketing platform built with Java 21, Spring Boot 3, Spring Cloud Gateway MVC, Apache Kafka, MySQL 8 (Flyway), Keycloak OAuth2/OIDC, Resilience4j, Bucket4j with Caffeine, Stripe Checkout, and a Vanilla JS frontend.

The system is designed around real-world high-concurrency and distributed reliability problems: preventing overselling under concurrent traffic, eliminating dual-write message loss, handling duplicate Kafka deliveries, avoiding cross-service database deadlocks, preventing IDOR access across user orders, and automatically releasing unpaid seat reservations.

---

## 1. System Architecture

```mermaid
flowchart TD
    FE["Frontend (Nocturne Stage UI :3000)"] --> GW["API Gateway (:8090)"]
    GW --> KC["Keycloak IAM (:8091)"]

    subgraph GW_PIPELINE["Gateway Filter & Security Pipeline"]
        CID["CorrelationIdFilter (X-Correlation-ID + MDC)"]
        RL["GatewayRateLimitFilter (Bucket4j + Caffeine)"]
        SEC["OAuth2 JWT Resource Server + JwtRoleConverter"]
        UID["UserIdentityHeaderFilter (X-User-Email)"]
    end

    GW --- GW_PIPELINE
    GW -->|"GET public / write ADMIN"| INV["Inventory Service (:8080)"]
    GW -->|"ROLE_CUSTOMER + X-User-Email"| BOOK["Booking Service (:8081)"]
    GW -->|"ROLE_CUSTOMER + X-User-Email"| ORD["Order Service (:8082)"]

    INV -->|"Optimistic Lock @Version + Retry"| DB[("MySQL 8 (:3103)")]
    BOOK -->|"Transactional Outbox Save"| DB
    ORD -->|"Order Ledger & Expiry Scan"| DB

    BOOK -->|"RestClient + Circuit Breaker"| INV
    ORD -->|"RestClient + Circuit Breaker"| INV

    BOOK -->|"@Scheduled Outbox Worker (sync ack)"| KAFKA[("Apache Kafka (:9092)")]
    KAFKA -->|"topic: booking"| ORD
    ORD -->|"@RetryableTopic backoff"| KRETRY[("booking-retry-* / booking.DLT")]
    STRIPE["Stripe Webhooks"] -->|"POST /orders/webhook (signature)"| ORD
```

---

## 2. End-to-End Request and Event Flows

### Core Reservation Sequence

```mermaid
sequenceDiagram
    actor User
    participant FE as Frontend (:3000)
    participant GW as API Gateway (:8090)
    participant INV as Inventory Service (:8080)
    participant BOOK as Booking Service (:8081)
    participant DB as MySQL (:3103)
    participant K as Kafka (:9092)
    participant ORD as Order Service (:8082)

    User->>FE: Browse catalog
    FE->>GW: GET /api/v1/inventory/events
    GW->>INV: Forward (public GET)
    INV-->>FE: Event list (capacity, leftCapacity, totalCapacity)

    User->>FE: Reserve tickets (Keycloak Bearer JWT)
    FE->>GW: POST /api/v1/booking {eventId, ticketCount}
    GW->>GW: Verify JWT, strip spoofed X-User-Email, inject verified email
    GW->>BOOK: Forward + X-User-Email + X-Correlation-ID
    BOOK->>DB: Find Customer by email
    BOOK->>INV: GET /api/v1/inventory/event/{id} (Circuit Breaker)
    BOOK->>DB: Save OutboxEvent (status=PENDING, eventUuid)
    BOOK-->>FE: 200 OK (BookingResponse)

    loop Every 5 seconds
        BOOK->>DB: Fetch top 50 PENDING OutboxEvent rows
        BOOK->>K: Publish BookingEvent to topic booking (5s ack timeout)
        BOOK->>DB: Mark PROCESSED (or increment retry_count -> FAILED at 5)
    end

    K-->>ORD: Deliver BookingEvent
    ORD->>DB: Check existsByEventUuid(eventUuid)
    ORD->>INV: PUT /api/v1/inventory/event/{id}/capacity/{count}
    INV->>DB: TransactionTemplate retry loop (max 3) with @Version
    ORD->>DB: Insert Order (status=PENDING, event_uuid)
```

### 2.1 Guest Event Discovery

- `SecurityConfig` permits unauthenticated `GET /api/v1/inventory/**` requests so visitors can browse the catalog and inspect event availability before signing in.
- `InventoryService` returns `capacity`, `leftCapacity`, and `totalCapacity` on `EventInventoryResponse` so both the frontend progress bars and `BookingService` read consistent fields.
- Administrative write endpoints (`POST`, `PUT`, `DELETE` on `/api/v1/inventory/**`) remain restricted to `ROLE_ADMIN`.

### 2.2 Authenticated Ticket Reservation and Transactional Outbox

- The frontend sends `POST /api/v1/booking` with only `{ eventId, ticketCount }` and the Keycloak `Authorization: Bearer <token>` header. Clients never supply `userId`.
- `UserIdentityHeaderFilter` runs after `BearerTokenAuthenticationFilter` inside Spring Security's filter chain. It reads the `email` claim from `JwtAuthenticationToken` and wraps the request via `HttpServletRequestWrapper` to overwrite `X-User-Email`. Unauthenticated requests have any client-supplied `X-User-Email` header stripped to prevent spoofing.
- `BookingService` resolves the `Customer` via `CustomerRepository.findByEmail(userEmail)`, checks live inventory through `RestClient` wrapped in a Resilience4j `@CircuitBreaker` (with connect/read timeouts and `503` fallback), generates a unique `eventUuid`, and writes an `OutboxEvent` (`status = PENDING`) inside the same database transaction.
- A `@Scheduled(fixedRate = 5000)` outbox worker scans up to 50 oldest `PENDING` rows and publishes them to Kafka topic `booking` with synchronous acknowledgment (`.get(5, TimeUnit.SECONDS)`).
  - On success: status transitions to `PROCESSED`.
  - On failure: `retry_count` is incremented and persisted; once `retry_count` reaches `MAX_RETRIES` (`5`), status transitions to `FAILED` so poison messages cannot block newer events.

### 2.3 Order Processing, Anti-Deadlock Ordering, and Kafka DLT

- `OrderService.orderEvent(BookingEvent)` consumes messages from Kafka topic `booking` using `@RetryableTopic(attempts = "4", backoff = @Backoff(delay = 2000, multiplier = 2.0), dltTopicSuffix = ".DLT")`.
- **Per-event idempotency**: checks `orderRepository.existsByEventUuid(eventUuid)` before doing any work. Replayed messages with the same `eventUuid` are skipped, while separate bookings by the same user for the same event remain distinct.
- **Anti-deadlock execution order**: `orderEvent` intentionally omits `@Transactional` around the remote HTTP call. Previously, inserting into `` `order` `` first held an InnoDB foreign-key shared lock on `event(id)` while calling `inventoryservice`, which waited on an exclusive lock on the same row, causing a 5-second read-timeout deadlock. Now:
  1. `orderservice` calls `PUT /api/v1/inventory/event/{id}/capacity/{count}` first.
  2. Only after receiving a `2xx` response does it persist `Order` (`status = PENDING`).
  3. If persisting `Order` fails, it compensates by calling `PUT /api/v1/inventory/event/{id}/restore/{count}` before rethrowing.
- `orderservice` configures `StringSerializer` and `JsonSerializer` for its Kafka producer so Spring Kafka can publish failed records to retry topics (`booking-retry-2000`, `booking-retry-4000`, `booking-retry-8000`) and finally `booking.DLT`, handled by `@DltHandler`.

### 2.4 High-Concurrency Optimistic Locking and Auto-Retry

- `Event` uses `@Version` for optimistic locking so concurrent updates never produce negative inventory.
- `InventoryService.updateEventCapacity` removes the method-level `@Transactional` annotation and executes each attempt inside `TransactionTemplate.executeWithoutResult(...)` for up to `MAX_RETRIES = 3` attempts.
  - Each retry opens a fresh transaction and reads the latest `version` and `leftCapacity` from MySQL (retrying inside a single `@Transactional` method would fail against the stale first-level cache and rollback-only transaction).
  - `IllegalArgumentException` (insufficient tickets) fails immediately without retrying.
  - Exhausted `org.springframework.orm.ObjectOptimisticLockingFailureException` conflicts are mapped by `GlobalExceptionHandler` to HTTP `409 Conflict`.
- `InventoryConcurrencyTest` (10 concurrent threads buying 1 ticket each from 10 available tickets) preserves exact consistency between successful purchases and remaining stock with zero overselling.

### 2.5 Order History, Cancellation, and Auto-Expiration

- **Anti-IDOR ownership checks**:
  - `GET /orders/history` accepts `@RequestHeader("X-User-Email")` (no `CustomerID` query parameter) and returns only the authenticated customer's orders.
  - `DELETE /orders/{orderId}/cancel` and `POST /orders/{orderId}/checkout` resolve the caller by `X-User-Email` and verify `customer.getId().equals(order.getCustomerId())` before allowing action.
- **Cancellation**: restricted to `PENDING` orders (`PAID` and `EXPIRED` are rejected to avoid double-restoring stock). Restores capacity via `PUT /api/v1/inventory/event/{id}/restore/{count}` before deleting the order row.
- **Auto-expiration (15-minute seat hold TTL)**:
  - `OrderServiceApplication` enables `@EnableScheduling`.
  - `OrderService.expireUnpaidOrders()` runs every 60 seconds (`@Scheduled(fixedRate = 60000)`), queries `findByStatusAndPlacedAtBefore("PENDING", LocalDateTime.now().minusMinutes(15))`, and loops over each candidate with an isolated `try/catch` block.
  - For each stale order, it calls `restoreEventCapacity`; on `2xx`, it sets status to `EXPIRED` and saves. A failure on one order is logged with `log.error` and does not abort processing of remaining candidates.

### 2.6 Stripe Checkout and Webhook Handling

- `POST /orders/{orderId}/checkout` verifies order ownership via `X-User-Email` and enforces `PENDING` status (rejecting both `PAID` and `EXPIRED` orders) before calling the Stripe API.
- `POST /orders/webhook` is publicly reachable at the gateway (stateless, no Keycloak JWT required) and verifies the `Stripe-Signature` header using `Webhook.constructEvent`.
- Missing or unparseable `orderId` metadata returns `400 Bad Request` so Stripe does not treat malformed payloads as `500` server failures.
- `OrderService.markOrderAsPaid` is idempotent: repeated webhook deliveries for an already `PAID` order return immediately without rewriting the database.
- Local testing note: the default `application.properties` uses placeholder keys (`sk_test_...`, `whsec_...`). Real Stripe checkout requires exporting `STRIPE_SECRET_KEY` and `STRIPE_WEBHOOK_SECRET`, updating the redirect URLs to port `3000`, and using an event priced at or above Stripe's minimum VND threshold (approximately 15,000 VND).

---

## 3. Microservices and Infrastructure Map

| Component | Port | Responsibility |
| --- | ---: | --- |
| Frontend (`frontend/`) | `3000` | Nocturne Stage poster-first UI, bespoke SVG stage artwork, lineup switcher, Keycloak JS SSO, E-Ticket order ledger |
| API Gateway (`apigateway/`) | `8090` | Spring Cloud Gateway MVC routing, rate limiting, correlation ID tracing, Keycloak JWT auth and header propagation |
| Inventory Service (`inventoryservice/`) | `8080` | Event and venue catalog, Flyway migrations (V1-V9), optimistic locking with retry |
| Booking Service (`bookingservice/`) | `8081` | Authenticated ticket reservation, transactional outbox table and scheduled publisher, Circuit Breaker client |
| Order Service (`orderservice/`) | `8082` | Kafka consumer with retry/DLT, idempotent order creation, anti-IDOR APIs, auto-expiration job, Stripe checkout/webhook |
| Keycloak IAM | `8091` | OAuth2/OIDC realm (`ticketing`), client (`ticketing-client`), role claims (`CUSTOMER`, `ADMIN`) |
| Apache Kafka | `9092` | Event broker (`booking`, `booking-retry-*`, `booking.DLT`) |
| Kafka UI | `8084` | Topic, message, and consumer group inspection |
| Schema Registry | `8083` | Local Kafka stack component |
| MySQL 8 | `3103` | Persistent schema (`ticketing`) shared by local demo services |

---

## 4. Security and Gateway Controls

- **Route Authorization (`SecurityConfig`)**:
  - Public: Swagger/OpenAPI routes, `/orders/webhook`, and `GET /api/v1/inventory/**`.
  - `ROLE_ADMIN`: `POST`, `PUT`, `DELETE` on `/api/v1/inventory/**`.
  - `ROLE_CUSTOMER`: `/api/v1/booking/**` and `/orders/**`.
- **Identity Header Propagation (`UserIdentityHeaderFilter`)**:
  - Not annotated with `@Component`; registered explicitly via `.addFilterAfter(new UserIdentityHeaderFilter(), BearerTokenAuthenticationFilter.class)` so it runs after JWT validation.
  - Prevents header spoofing by replacing or stripping `X-User-Email` on every request.
- **Role Mapping (`JwtRoleConverter`)**:
  - Extracts `realm_access.roles` from the Keycloak JWT and maps them to Spring `ROLE_*` authorities.
- **Correlation ID Tracing (`CorrelationIdFilter`)**:
  - Reads or generates `X-Correlation-ID`, forwards it to downstream services via `HttpServletRequestWrapper`, echoes it on the response, and attaches it to SLF4J `MDC` (`correlationId`) with guaranteed cleanup in `finally`.
- **Rate Limiting (`GatewayRateLimitFilter`)**:
  - Bucket4j token bucket (30 requests/minute per client IP) backed by a bounded Caffeine cache (`maximumSize = 10_000`, `expireAfterAccess = 10m`). Excludes `/actuator` and `/orders/webhook`.

---

## 5. Database Schema and Flyway Migrations

Migrations live under `inventoryservice/src/main/resources/db/migration/` (all services use `spring.jpa.hibernate.ddl-auto=none`):

| Version | File | Change |
| --- | --- | --- |
| V1 | `V1__init.sql` | Create `venue` and `event` tables |
| V2 | `V2__add_ticket_column_in_event_table.sql` | Add `ticket_price` column to `event` |
| V3 | `V3__create_customer_table.sql` | Create `customer` table |
| V4 | `V4__create_order_table.sql` | Create `` `order` `` table with foreign keys to `customer` and `event` |
| V5 | `V5__seed_demo_data.sql` | Seed venues (`Saigon Exhibition Center`, `Hanoi Opera House`), events, and customers (`id=1`, `id=2`) |
| V6 | `V6__add_status_column_to_order_table.sql` | Add `status` column to `` `order` `` |
| V7 | `V7__add_version_column_to_event_table.sql` | Add `version` column to `event` for optimistic locking |
| V8 | `V8__create_outbox_events_table.sql` | Create `outbox_events` table and index on `(status, created_at)` |
| V9 | `V9__add_outbox_retry_and_order_event_uuid.sql` | Add `retry_count` to `outbox_events` and unique `event_uuid` to `` `order` `` |

---

## 6. Running Locally

### Prerequisites

- Java 21
- Docker and Docker Compose
- Python 3 (to serve the static frontend)

### Step 1: Start Infrastructure Containers

From the repository root:

```bash
docker compose -f docker-compose-local.yml up -d
```

### Step 2: Start the Four Microservices

In separate terminals (set `JAVA_HOME` to a JDK 21 installation if your shell defaults to another version):

```bash
cd inventoryservice && ./mvnw spring-boot:run
cd bookingservice && ./mvnw spring-boot:run
cd orderservice && ./mvnw spring-boot:run
cd apigateway && ./mvnw spring-boot:run
```

Start `inventoryservice` first (or wait for it to finish Flyway migrations V1-V9) before sending booking/order traffic.

### Step 3: Serve the Frontend

```bash
cd frontend && python3 -m http.server 3000
```

### Local URLs and Demo Accounts

- Frontend: `http://localhost:3000`
- API Gateway Swagger UI: `http://localhost:8090/swagger-ui.html`
- Kafka UI: `http://localhost:8084`
- Keycloak Admin Console: `http://localhost:8091` (`admin` / `admin`)

Pre-configured realm users (`docker/keycloak/realms/ticketing-realm.json`):

| Role | Username | Password | Mapped Customer |
| --- | --- | --- | --- |
| `CUSTOMER` | `customer` | `customer123` | `customer@example.com` (ID `1`) |
| `ADMIN` | `admin` | `admin123` | `admin@example.com` (ID `2`) |

### Optional Stripe Environment Variables

```bash
export STRIPE_SECRET_KEY=sk_test_your_key
export STRIPE_WEBHOOK_SECRET=whsec_your_secret
```

---

## 7. Testing and CI

Each service has its own Maven wrapper and H2-backed test suite (no running Docker stack required for unit tests):

```bash
cd apigateway && ./mvnw -B test
cd inventoryservice && ./mvnw -B test
cd bookingservice && ./mvnw -B test
cd orderservice && ./mvnw -B test
```

Key test classes:

- `apigateway`: `CorrelationIdFilterTest`, `UserIdentityHeaderFilterTest`, `JwtRoleConverterTest`, `GatewayFiltersTest`, `ApiGatewayApplicationTests`.
- `inventoryservice`: `InventoryServiceTest` (including optimistic lock retry success and exhaustion), `InventoryConcurrencyTest`, `MicroservicesApplicationTests`.
- `bookingservice`: `BookingServiceTest` (email-based customer resolution), `OutboxAndCircuitBreakerTest` (including outbox max-retry exhaustion to `FAILED`), `BookingServiceApplicationTests`.
- `orderservice`: `OrderServiceTest` (idempotency, anti-IDOR ownership checks, `markOrderAsPaid`, `expireUnpaidOrders`, `EXPIRED` guards), `PaymentControllerTest` (`PAID`/`EXPIRED` checkout guards, invalid webhook signature), `IdempotentOrderServiceTest` (`eventUuid` deduplication), `OrderServiceApplicationTests`.

Note: `@SpringBootTest` tests in `orderservice` initialize Kafka listeners; when no broker is listening on `localhost:9092`, `OrderServiceApplicationTests` waits for the admin client timeout before succeeding.

GitHub Actions (`.github/workflows/ci.yml`) runs `./mvnw -B test` across all four services on Java 21 (Temurin) and validates `docker compose config`.

---

## 8. Frontend Structure

The static frontend (`frontend/`) requires no build step:

- `index.html`: Sticky header, interactive Hero Spotlight with Featured Lineup Switcher, poster-first catalog grid, My Orders E-Ticket ledger, Admin Console, themed booking pass modal, and collapsible Developer Sandbox popover.
- `style.css`: Nocturne Stage dark palette with per-event theme tokens (`summit`, `night`, `concert`, `stage`), WCAG AA contrast, visible `:focus-visible` outlines, 44px minimum touch targets, responsive breakpoints, and `prefers-reduced-motion` support.
- `app.js`: Keycloak silent SSO, live catalog search and category filtering, dynamic hero theming, JWT-authenticated booking and order management, and admin CRUD.
- `assets/*.svg`: Four bespoke 16:9 architectural stage vector posters (`event-summit.svg`, `event-opera-night.svg`, `event-festival.svg`, `event-gala.svg`).
- `success.html` / `cancel.html`: Stripe checkout return pages redirecting back to `index.html#orders`.
