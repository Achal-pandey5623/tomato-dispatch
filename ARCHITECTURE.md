# Tomato Dispatch — Architecture

## 1. High-Level Architecture

```mermaid
flowchart LR
    C[Customer / React UI] -->|REST + Idempotency-Key| API[Spring Boot 3 API]
    R[Rider App 5s pings] -->|POST /api/riders/:id/location| API
    M[Restaurant] -->|POST /api/orders/:id/status| API
    P[Payment Provider] -->|HMAC-SHA256 Webhook| API
    API -->|SSE /api/orders/:id/track| C

    API --> SVC[Domain Services & State Machine]
    SVC -->|Transactions + Pessimistic Locks| DB[(PostgreSQL / H2)]
    SVC -->|GEO + Last-Seen ZSET| GEO[(Redis GEO / In-Memory Store)]
    SVC -->|afterCommit Enqueue| Q[(Redis List / BlockingQueue)]
    Q --> W[Async Dispatch Worker Pool]
    W -->|Nearest + Capacity + Batching| GEO
    W -->|Atomic Offer + Lock| DB
    W -->|Broadcast Events| RT[Realtime SSE Broker]
    API -->|Read-Only Tool Calls| AI[AI Support Module]
    AI --> DB
    AI --> GEO
```

### Module Structure (`backend/src/main/java/com/tomato/dispatch`)
- **`auth/`** — Stateless JWT issuance & verification (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), role-based access control via Spring Security, login/register endpoints.
- **`actor/`** — `User`, `Restaurant`, `Rider` entities and feature-flagged `POST /api/eval/actors`.
- **`order/`** — `Order`, `OrderEvent`, `IdempotencyRecord`, strict state machine (`OrderStatus`), payment-before-accept gate, after-commit dispatch triggering.
- **`payment/`** — Raw-body HMAC-SHA256 signature verification (`X-Signature: t=<unix>,v1=<hex>`), timestamp skew check, replay deduplication via `payment_webhook_events`.
- **`location/`** — `RiderLocationStore` abstraction with `RedisGeoLocationStore` (`prod`) and `InMemoryGeoLocationStore` (`local`/`test`); scheduled 60s silent-rider offline sweep.
- **`dispatch/`** — `DispatchQueue` abstraction (`RedisDispatchQueue` / `InMemoryDispatchQueue`), `DispatchWorker` thread pool, `DispatchService` (expanding radius search, batching detour check, surge multiplier, 30s offer timeout sweeper, atomic accept).
- **`tracking/`** — `RealtimeBroker` managing `SseEmitter` subscriptions per order, recalculating ETA on every rider ping, heartbeats every 15s.
- **`support/`** — `AiSupportService` & `SupportTools` executing 5 read-only tool calls against live DB/location state so answers never fabricate a status; delay classifier for ops.
- **`ops/`** — Admin dashboard endpoints (`/api/ops/overview`, `/orders`, `/riders`, `/offers`, `/delays`).
- **`common/` & `config/`** — Consistent `ApiError` handler, `GeoUtils` (Haversine + ETA), `RateLimitFilter`, OpenAPI (`/docs`).

---

## 2. Data Model

| Table | Primary Key | Key Columns & Constraints |
|---|---|---|
| `users` | `id` | `email` (UNIQUE), `password_hash`, `role`, `name`, `created_at` |
| `restaurants` | `id` | `owner_user_id` (FK `users`), `name`, `lat`, `lng` |
| `riders` | `id` | `user_id` (FK `users`, UNIQUE), `capacity` (`>= 1`), `active_load` (`0 <= active_load <= capacity`), `online`, `last_lat`, `last_lng`, `last_seen_at`, `version` |
| `orders` | `id` | `customer_id`, `restaurant_id`, `assigned_rider_id`, `status`, `payment_status`, `total` (`> 0`), `paid_amount`, `pickup_lat/lng`, `dropoff_lat/lng`, lifecycle timestamps, `delay_reason`, `version` |
| `order_events` | `id` | `order_id` (FK `orders`), `event_type`, `from_status`, `to_status`, `actor_id`, `actor_role`, `payload_json`, `created_at` |
| `idempotency_keys` | `(actor_id, idem_key)` | `request_hash`, `response_status`, `response_body`, `order_id` |
| `payment_webhook_events` | `event_id` | `event_type`, `order_id`, `amount`, `raw_payload`, `processed_at` |
| `dispatch_offers` | `id` | `order_id`, `rider_id`, `status`, `distance_km`, `score`, `batch_order`, `offered_at`, `expires_at`, `responded_at`, `accepted_order_guard` (**UNIQUE**) |
| `dispatch_queue_jobs` | `id` | `order_id`, `attempt`, `status`, `available_at`, `created_at` |

---

## 3. Core Flows & Concurrency Guarantees

### Preventing Double Assignment (M4)
Three independent layers prevent two riders from ever claiming the same order:
1. **Pessimistic row locking in strict order (`Order → Rider`)**: `SELECT ... FOR UPDATE` on `orders` and `riders` prevents deadlocks and serializes concurrent accept requests.
2. **Atomic conditional SQL updates**:
   - `UPDATE orders SET assigned_rider_id = :riderId WHERE id = :orderId AND assigned_rider_id IS NULL AND status = 'READY'` (must affect 1 row)
   - `UPDATE riders SET active_load = active_load + 1 WHERE id = :riderId AND active_load < capacity` (must affect 1 row)
   - `UPDATE dispatch_offers SET status = 'ACCEPTED', accepted_order_guard = :orderId WHERE id = :offerId AND order_id = :orderId AND rider_id = :riderId AND status = 'PENDING' AND expires_at > :now` (must affect 1 row)
   If any update affects 0 rows, the entire transaction rolls back and returns `409 Conflict`.
3. **Database `UNIQUE` constraint**: `uq_dispatch_accepted_order UNIQUE (accepted_order_guard)` guarantees at the storage layer that at most one offer per order can ever be `ACCEPTED`.

### Handling Rider Accept After 30s Timeout
- Every offer has `expires_at = offered_at + 30s`.
- A background scheduler runs every 1s (`expireTimedOutOffers()`), marks expired `PENDING` offers as `EXPIRED`, and re-enqueues the order for the next nearest rider.
- Even if a rider calls `POST /api/riders/:id/offers/:offerId/accept` in the millisecond **before** the sweeper runs, the SQL predicate `AND expires_at > :now` evaluates to false (`0 rows updated`) and the API immediately returns `409 Conflict` (`OFFER_NOT_AVAILABLE`).

### Scaling Rider Location Writes (5s Pings)
- In the `prod` profile, high-frequency pings write to **Redis GEO** (`GEOADD riders:geo lng lat riderId`) and a sorted set (`ZADD riders:seen epochMs riderId`) for O(log N) geospatial radius queries and O(log N) stale-rider eviction.
- Silent riders (`now - last_seen_at > 60s`) are excluded at query time and swept offline by a scheduled job every 5s.
- Only active SSE subscribers for that rider's assigned orders trigger ETA recalculation and event emission — idle pings do zero broadcast work.
- For even higher scale (50k+ orders/day, thousands of riders/sec): batch DB persistence of `last_lat/last_lng` via write-behind buffer, shard Redis GEO by city/region key, and partition the dispatch queue by geohash cell.

---

## 4. Key Trade-Offs

| Decision | Trade-off Chosen | Why |
|---|---|---|
| **Modular monolith** | Single Spring Boot deployable with clean package boundaries | Simpler deployment, zero network hops between order & dispatch transactions, easy to split later |
| **Dual profile (`local` vs `prod`)** | H2 + in-memory geo/queue locally; PostgreSQL + Redis in `prod` | Zero-install local dev/testing while production uses real Postgres + Redis GEO |
| **SSE instead of WebSockets** | Server-Sent Events on `GET /api/orders/:id/track` | One-way server→client stream matches tracking use case, auto-reconnects natively in browsers, works cleanly over HTTP/proxies |
| **Pessimistic lock + conditional SQL + UNIQUE guard** | Slight lock contention on hot orders | Eliminates double-assignment and over-capacity bugs with mathematical certainty |
| **Deterministic AI fallback** | Uses OpenAI-compatible API if `AI_API_KEY` is set; grounded tool-call synthesizer otherwise | Guarantees M7 never hallucinates statuses and works reliably even without an external API key |
