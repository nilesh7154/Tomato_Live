# Tomato Live — Requirement Traceability Matrix

This matrix tracks every mandatory, automated-evaluation, testing, and bonus requirement for **Tomato Live** (`M1`–`M7`, `EVAL`, `G1`–`G2`, `B1`–`B3`, and Phase 1 Infrastructure).

Status legend:
- `PENDING` — Not yet implemented
- `IN_PROGRESS` — Currently being implemented or partially verified
- `VERIFIED_LOCAL` — Implemented and verified locally against running dependencies/tests
- `VERIFIED_LIVE` — Verified on the live public deployment

---

## Phase 1: Infrastructure, Build & Core Endpoints

| Requirement ID | Official Requirement | Implementation Files | API Endpoints | Database Constraints | Test Cases | Local Verification Status | Live Verification Status | Known Limitations |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `INFRA-01` | Spring Boot 3.x (Java 21) modular monolith setup with Maven, Actuator, and Swagger UI at `/docs` | `backend/pom.xml`, `TomatoLiveApplication.java`, `OpenApiConfig.java`, `SecurityConfig.java`, `application*.yml` | `GET /actuator/health`, `GET /docs`, `GET /v3/api-docs` | `spring.jpa.hibernate.ddl-auto=validate`, Flyway enabled | `TomatoLiveApplicationTests` | `VERIFIED_LOCAL` | `PENDING` | Verified on local port `8081` because host `httpd` (PID `6348`) occupies `8080` |
| `INFRA-02` | Docker Compose infrastructure for PostgreSQL (host `5433`), Redis (`6379`), RabbitMQ (`5672`/`15672`) with healthchecks | `docker-compose.yml`, `backend/Dockerfile`, `.env.example` | N/A | Persistent volumes, healthchecks | Infrastructure startup & health verification | `VERIFIED_LOCAL` | `PENDING` | None |

---

## Mandatory Modules (`M1`–`M7` & Evaluation Hooks)

| Requirement ID | Official Requirement | Implementation Files | API Endpoints | Database Constraints | Test Cases | Local Verification Status | Live Verification Status | Known Limitations |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `M1-AUTH` | JWT stateless auth, BCrypt, 4 roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), ownership checks, consistent JSON error envelope, secure CORS | `V1__init_schema.sql`, `GlobalExceptionHandler.java`, `SecurityConfig.java`, `JwtService.java`, `JwtAuthenticationFilter.java`, `AuthController.java`, `AuthService.java`, `User.java` | `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me` | `users.email` unique, `chk_users_role`, BCrypt hash `NOT NULL` | `AuthAndEvalIntegrationTest` (Scenarios 1–4) | `VERIFIED_LOCAL` | `PENDING` | None |
| `EVAL-01` | Automated evaluation actor provisioning (`EVAL_ENABLED`), creates actors, JWTs, capacities, coordinates near location | `EvalController.java`, `EvalService.java`, `EvalActorsRequest.java`, `EvalActorsResponse.java`, `EvalProperties.java` | `POST /api/eval/actors` | Unique `users.email` & UUID PKs, `chk_riders_capacity_positive` | `AuthAndEvalIntegrationTest`, `EvalDisabledIntegrationTest` (Scenario 35) | `VERIFIED_LOCAL` | `PENDING` | None |
| `M2-STATE` | Order lifecycle `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` + `CANCELLED`, status history, timestamps, payment-before-accept, rider-before-pickup, capacity release once | `Order.java`, `OrderItem.java`, `OrderStatusHistory.java`, `OrderService.java`, `OrderController.java`, `OutboxEvent.java`, `RiderCapacityReleaseService.java` | `POST /api/orders`, `GET /api/orders/{id}`, `POST /api/orders/{id}/status` | `chk_orders_status`, `chk_orders_total_positive`, `uq_rider_assignments_order`, `chk_riders_capacity_bounds` | `OrderIntegrationTest` (Scenarios 5–7, 25–26) | `VERIFIED_LOCAL` | `PENDING` | None |
| `M2-IDEMP` | Transactional `Idempotency-Key` scoped to customer, normalized payload fingerprint, concurrent retry safety | `IdempotencyKey.java`, `IdempotencyKeyRepository.java`, `OrderService.java`, `HashUtils.java` | `POST /api/orders` (`Idempotency-Key` header) | `uq_idempotency_customer_key` unique constraint on `(customer_id, idempotency_key)` | `OrderIntegrationTest` (Scenarios 8–10, 10-thread concurrency) | `VERIFIED_LOCAL` | `PENDING` | None |
| `M3-LOC` | Rider 5s GPS pings stored in Redis GEO + freshness sorted set/hash, 60s server-timestamp offline detection, stale ping guard, radius search | `RiderLocationController.java`, `RiderLocationService.java`, `LocationProperties.java`, `SchedulingConfig.java` | `POST /api/riders/{id}/location` | Zero PostgreSQL writes per ping; Redis `riders:geo` + `riders:last_seen` + `rider:loc:{id}` | `RiderLocationIntegrationTest`, `RiderLocationRedisFailureTest` (Scenarios 16–18) | `VERIFIED_LOCAL` | `PENDING` | None |
| `M4-DISPATCH` | Asynchronous RabbitMQ dispatch via transactional outbox, publisher confirms, DLQ, bounded retry, Redis GEO + PostgreSQL pessimistic/atomic capacity reservation, 30s offer expiry, reassignment | `RabbitMqConfig.java`, `OutboxPublisher.java`, `OutboxPollingScheduler.java`, `DispatchService.java`, `DispatchReservationService.java`, `OfferAcceptanceService.java`, `OfferExpirationService.java`, `OfferExpirationScheduler.java`, `DispatchWorker.java`, `RiderOffersController.java`, `RiderRepository.java` | `GET /api/riders/{id}/offers`, `POST /api/riders/{id}/offers/{offerId}/accept` | `uq_dispatch_offers_one_pending_per_order`, `uq_rider_assignments_order`, `uq_rider_assignments_offer`, `chk_riders_capacity_bounds` | `DispatchIntegrationTest` (Scenarios 19–24, 27–28, concurrency & crash recovery) | `VERIFIED_LOCAL` | `PENDING` | None |
| `M5-TRACK` | Authenticated SSE order tracking, ownership check, initial snapshot, live coordinates, status updates, Haversine ETA, heartbeats, terminal state handling | TrackingService, TrackingController, EtaCalculator, RedisPubSubConfig | `GET /api/orders/{id}/track` | Read-only from authoritative order/assignment + Redis location | OrderIntegrationTest, SimulationIT | `VERIFIED_LOCAL` | `PENDING` | Snapshot, heartbeat, ownership and terminal cleanup tested. EtaCalculatorTest verifies changing distance and terminal states. Live SSE unverified. |
| `M6-PAY` | Raw-body HMAC-SHA256 `X-Signature` verification, constant-time compare, timestamp tolerance, amount/order validation, atomic payment state, idempotent `webhook_events` | `PaymentWebhookController.java`, `PaymentWebhookService.java`, `PaymentWebhookSignature.java`, `WebhookEvent.java`, `WebhookEventRepository.java`, `PaymentProperties.java`, `simulator/mock_payment_webhook.py` | `POST /api/payments/webhook` | `uq_webhook_events_event_id`, `uq_payments_order`, `chk_payments_amount_positive` | `PaymentWebhookIntegrationTest` (Scenarios 11–15, 8-thread duplicate race) | `VERIFIED_LOCAL` | `PENDING` | None |
| `M7-AI` | Spring AI real tool calling (`getOrderStatus`, `getOrderTimeline`, `getRiderLocation`, `getEstimatedDeliveryTime`, `classifyDelayReason`), ownership enforcement inside tools, grounded responses, outage fallback | SupportController, SupportService, OrderTools | `POST /api/support/ask` | `support_logs` persistence | OrderToolsTest, OrderIntegrationTest | `IN_PROGRESS` | `PENDING` | Local Spring AI HTTP fixture and fallback tested. Live provider unverified. |

---

## Testing, Simulation & Load Testing (`G1`–`G2`)

| Requirement ID | Official Requirement | Implementation Files | API Endpoints | Database Constraints | Test Cases | Local Verification Status | Live Verification Status | Known Limitations |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `G1-TESTS` | Integration & concurrency test suite (all 35 mandatory scenarios) using Testcontainers and injectable `Clock` | backend/src/test/java/com/tomatolive | All `/api/**` | Full Flyway PostgreSQL schema | DispatchIntegrationTest, OrderIntegrationTest, PaymentWebhookIntegrationTest and module tests | `IN_PROGRESS` | `PENDING` | Full 35-scenario mapping unverified |
| `G2-SIM` | End-to-end HTTP simulator (200 orders, 100 moving riders, 5s pings, signed webhooks, SSE checks) | simulator/run.py, SimulationIT | All `/api/**` | Verified via API assertions | Observed capacity and final assignment checks | `VERIFIED_LOCAL` | `PENDING` | 200/200 delivered in 86.16 s after actor setup. HTTP p95 828 ms |
| `G2-LOAD` | Load test (100 riders, 300 orders in 2-minute window, latency & throughput metrics) | load-tests/run.ps1, SimulationIT | All `/api/**` | HTTP observations | Observed capacity and final assignment checks | `VERIFIED_LOCAL` | `PENDING` | 300/300 delivered in 77.59 s after actor setup. HTTP p95 969 ms |

---

## Bonus Features (`B1`–`B3`)

| Requirement ID | Official Requirement | Implementation Files | API Endpoints | Database Constraints | Test Cases | Local Verification Status | Live Verification Status | Known Limitations |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `B1-RATELIMIT` | Redis token-bucket / sliding-window rate limiting returning HTTP 429 | Planned (`security/` / `common/`) | Auth, orders, location, support, eval | Redis keys | Rate limit verification tests | `PENDING` | `PENDING` | Phase 11 |
| `B2-BATCHING` | Route-compatible two-order batching respecting capacity & ETA impact | Planned (`dispatch/`) | Dispatch worker / offers | Same capacity & assignment invariants | Batching concurrency tests | `PENDING` | `PENDING` | Phase 11 |
| `B3-SURGE` | Configurable surge-aware dispatch scoring keeping nearest-rider default | Planned (`dispatch/`) | Dispatch worker / config | Same capacity & assignment invariants | Scoring strategy tests | `PENDING` | `PENDING` | Phase 11 |
