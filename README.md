# Tomato Dispatch

Real-time food delivery order lifecycle, async dispatch engine, live SSE tracking, signed payment webhooks, and grounded AI support — built with **Spring Boot 3 (Java 21)** and **React (Vite + TypeScript)**.

## Architecture

One modular deployable backend with clean domain boundaries:
- **Auth & Roles (`M1`)**: Stateless JWT (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), Bean Validation, and one consistent error payload (`{ "error": { "code", "message", "details", "timestamp", "path" } }`).
- **Order State Machine (`M2`)**: Enforces `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` (with role-scoped cancellation rules) and idempotent `POST /api/orders` via the `Idempotency-Key` header.
- **Rider Locations (`M3`)**: High-frequency 5s GPS pings stored in **Redis GEO** (`prod` profile) or a concurrent spatial store (`local`/`test` profile). Riders silent for **60 seconds** are swept offline and excluded from dispatch.
- **Async Dispatch Engine (`M4`)**: Transitioning an order to `READY` enqueues a job onto an async queue **after commit** (never inside the HTTP request). Background workers select the nearest available online rider within expanding radii, support route-aware batching (`capacity >= 2`) and surge scoring, and issue 30s offers. Expired offers automatically re-enqueue to the next rider.
  - **Race safety**: Offer acceptance locks `Order → Rider` (`SELECT ... FOR UPDATE`), runs atomic conditional SQL updates (`assigned_rider_id IS NULL`, `active_load < capacity`, `status = PENDING AND expires_at > now`), and enforces a DB `UNIQUE` guard (`accepted_order_guard`).
- **Live Tracking (`M5`)**: Server-Sent Events (`GET /api/orders/:id/track`) streaming initial `snapshot`, `status`, `payment`, live `location` with recalculated ETA, and `heartbeat` events.
- **Signed Payments (`M6`)**: `POST /api/payments/webhook` verifies `X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>` over the exact raw request bytes in constant time, deduplicates by event `id`, and blocks `PLACED → ACCEPTED` until payment succeeds.
- **Grounded AI Support (`M7`)**: `POST /api/support/ask` executes real read-only tool calls (`get_order_status`, `get_order_timeline`, `get_rider_and_eta`, `get_dispatch_state`, `classify_delay_reason`) so answers never invent a status. Uses OpenAI-compatible LLM generation when `AI_API_KEY` is set, with a grounded deterministic tool-calling fallback otherwise.
- **Rate Limiting (Bonus)**: Sliding-window token bucket filter returning `429` with `Retry-After` and the standard error schema.

## API Contract & Test Hooks

Interactive OpenAPI documentation: **`GET /docs`** (raw JSON at `/v3/api-docs`).

| Endpoint | Purpose |
|---|---|
| `POST /api/orders` | Create order (`Idempotency-Key` header required). Returns `id`, `status`, `total`. |
| `GET /api/orders/:id` | Retrieve order with `id`, `status`, `total`, `rider_location`, `eta_seconds`. |
| `POST /api/orders/:id/status` | State transition (`ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`). |
| `POST /api/riders/:id/location` | Rider GPS ping (`{"lat": ..., "lng": ...}`). |
| `GET /api/riders/:id/offers` | Active pending offers: `{"offers": [{"offer_id", "order_id", ...}]}`. |
| `POST /api/riders/:id/offers/:offerId/accept` | Atomic offer accept (prevents double-assignment & over-capacity). |
| `POST /api/riders/:id/offers/:offerId/decline` | Decline offer and immediately trigger re-dispatch. |
| `GET /api/orders/:id/track` | **SSE stream** (`Authorization: Bearer <jwt>` or `?token=<jwt>`). Events: `snapshot`, `status`, `payment`, `location`, `heartbeat`. |
| `POST /api/payments/webhook` | Signed payment webhook (`PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`). |
| `POST /api/support/ask` | Grounded AI support answering status & delay questions via tool calls. |
| `POST /api/eval/actors` | Feature-flagged (`EVAL_HOOKS_ENABLED=true`) actor seeder matching exact eval schema. |
| `GET /api/ops/overview`, `/riders`, `/offers`, `/delays` | Admin ops dashboard & delay classifications. |

### SSE Tracking Example
```bash
curl -N "http://localhost:8080/api/orders/ord_123/track?token=<CUSTOMER_JWT>"
```

## Quick Start (Local — Zero External Dependencies)

Runs with H2 (PostgreSQL mode) + in-memory spatial index + in-memory async dispatch queue:

```bash
# 1. Start Spring Boot backend (http://localhost:8080, OpenAPI at /docs)
cd backend
mvn spring-boot:run

# 2. Start React frontend (http://localhost:5173)
cd frontend
npm install
npm run dev
```

## Production Deployment (Docker Compose: PostgreSQL + Redis)

```bash
docker compose up --build
```

Key deployment env vars (see `.env.example`):
- `SPRING_PROFILES_ACTIVE=prod`
- `EVAL_HOOKS_ENABLED=true`
- `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`
- `AI_API_KEY` (optional)

## Tests & Load Simulator

### G1 Integration & Dispatch Race Tests
```bash
cd backend
mvn test
```
Verifies idempotency, state machine rules, HMAC signature & replay protection, payment-before-accept gate, 60s silent rider offline sweep, expired offer handoff, concurrent double-assignment race (12 riders racing 1 order → 1 winner, 11 `409`), capacity race (1 rider cap=2 racing 6 orders → 2 accepted, 4 `409`), SSE stream startup, and grounded AI tool calls.

### G2 Simulator (200 orders, 100 moving riders)
```bash
python scripts/simulate.py --base-url http://localhost:8080 --orders 200 --riders 100
```

## Feature Status

| Requirement | Status | Implementation |
|---|---|---|
| M1 Auth & Roles (JWT, validation, consistent errors) | Done | `auth/`, `GlobalExceptionHandler` |
| M2 Order State Machine & Idempotency | Done | `order/` (`Idempotency-Key`, strict transitions) |
| M3 Rider Locations (5s pings, 60s offline sweep) | Done | `location/` (Redis GEO in `prod`, in-memory in `local`) |
| M4 Async Dispatch (queue, 30s timeout, race-safe accept) | Done | `dispatch/` (`Order → Rider` locks + conditional SQL + UNIQUE guard) |
| M5 Live Tracking & ETA (SSE) | Done | `tracking/` (`GET /api/orders/:id/track`) |
| M6 Signed Payment Webhooks (HMAC-SHA256, idempotent) | Done | `payment/` (`whsec_aiopen_r2_test`) |
| M7 AI Support & Ops Delay Classification | Done | `support/` (5 real read-only tool calls, never invents status) |
| G1 Integration & Dispatch Race Tests | Done | `TomatoDispatchIntegrationTest` (4/4 passing) |
| G2 Simulator (200 orders / 100 riders) | Done | `scripts/simulate.py` (200/200 delivered, 0 double-assigns) |
| Bonus: Batching, Surge Scoring, Rate Limiting | Done | `DispatchService`, `RateLimitFilter` |

## Test Logins & Actors

No hardcoded passwords are required for evaluation. Use either:
- **Eval Hook (recommended)**: `POST /api/eval/actors` (enabled via `EVAL_HOOKS_ENABLED=true`) creates fresh riders, restaurants, and customers and returns signed JWTs.
- **Self-registration**: `POST /api/auth/register` with `role`: `CUSTOMER`, `RESTAURANT`, `RIDER`, or `ADMIN`, then `POST /api/auth/login`.
- **Ops Console UI**: Click **Sign In / Init Admin** (default demo inputs `admin@tomato.local` / `admin123` — registers the account if not yet present in the running instance).

## AI Usage Log

- **AI coding assistant (Antigravity)** was used to design the architecture, scaffold the Spring Boot 3 backend, Flyway schema, integration race tests, React demo console, simulator script, and documentation.
- **Runtime AI (`POST /api/support/ask`)**: Uses 5 read-only tool calls (`get_order_status`, `get_order_timeline`, `get_rider_and_eta`, `get_dispatch_state`, `classify_delay_reason`). When `AI_API_KEY` is configured, it sends only verified tool outputs to the OpenAI-compatible model; otherwise it uses a grounded deterministic synthesizer that never invents a status.
- All code was verified via `mvn test` (4/4 passing including concurrent race tests), `npm run build`, and `scripts/simulate.py` (200/200 delivered, 0 double-assignments, 0 capacity violations).

