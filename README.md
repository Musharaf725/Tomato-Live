# Tomato Live

**Live service:** [https://tomato-live-y035.onrender.com](https://tomato-live-y035.onrender.com)

**Links:** [API docs](https://tomato-live-y035.onrender.com/docs) · [Health](https://tomato-live-y035.onrender.com/actuator/health)

Tomato Live is a Java 17 / Spring Boot REST backend for food orders, signed
payments, rider dispatch, live order tracking, and AI-assisted customer
support. It uses PostgreSQL for application state and transactional queue
work. See [ARCHITECTURE.md](./ARCHITECTURE.md) for the architecture, data
model, request flows, and trade-offs. Browse the deployed API documentation at
`/docs`.

## Architecture

```mermaid
flowchart LR
    Client[Clients and evaluators] --> API[REST API / JWT]
    API --> DB[(PostgreSQL)]
    API -->|same transaction| Outbox[Transactional outbox]
    Outbox -->|FOR UPDATE SKIP LOCKED| Worker[Dispatch / lifecycle workers]
    Worker --> DB
    API -->|events after commit| SSE[SSE tracking and ETA]
    Rider[Rider app] -->|location upsert| DB
    Support[Support API] --> Tools[Typed order and dispatch tools]
    Tools --> DB
    Support -. optional function calls .-> Gemini[Google Gemini]
```

### Modules

| Module | Responsibility |
|---|---|
| Auth | Registration, login, stateless HS256 JWTs, role claims |
| Orders | Idempotent order creation, order reads, state transitions |
| Payments | Raw-body HMAC webhook verification and event deduplication |
| Riders | Rider location updates |
| Dispatch | PostgreSQL outbox worker, offer lifecycle, capacity reservation and recovery |
| Tracking | After-commit SSE events, subscriber lifecycle, ETA calculation |
| Support | Access-checked support tools, deterministic delay classification, optional Gemini client |
| Eval | Opt-in test actor creation hook; not a production customer API |

## Feature status

| Requirement | Status | Implementation |
|---|---|---|
| M1 Authentication and roles | Done | JWT authentication for customer, restaurant, rider, and admin; request validation and standard API errors. |
| M2 Orders and state machine | Done | Idempotent creation, legal role-checked transitions, and persisted history. |
| M3 Rider locations | Done | Latest-location PostgreSQL upsert, online/freshness checks, and offline handling. |
| M4 Dispatch | Done | Async outbox/recovery dispatch, nearest-first offers, database capacity guards, expiry and re-offer. |
| M5 Live tracking | Done | Authenticated SSE snapshots and events with calculated ETA. |
| M6 Payments | Done | Signed, timestamp-checked and idempotent payment webhook. |
| M7 AI support | Done | Tool-grounded support and deterministic delay classification; Gemini is optional and requires configuration. |
| G1 Dispatch race tests | Done | Integration coverage includes concurrent dispatch, acceptance, and capacity checks. |
| G2 Simulator | Done | Configurable local simulator supports 100 riders and 200 orders; it is bounded and loopback-only. |
| Rate limiting | Done | Configurable in-process token buckets with route-specific limits and exemptions. |

Database changes are append-only Flyway migrations. PostgreSQL is the source
of truth for orders, locations, offers, and queue state. SSE subscribers are
held in memory and make the live-tracking deployment single-instance.

## Quick start

### Prerequisites

- JDK 17
- PostgreSQL with an application database and a separate test database
- PowerShell on Windows (the commands below use the repository Maven wrapper)

Copy `.env.example` to `.env`, then fill in the required database credentials
and secrets locally. Do not commit `.env`; it is git-ignored.

```powershell
Copy-Item .env.example .env
# Edit .env and supply the required values.
.\mvnw.cmd spring-boot:run
```

The application imports `.env` when it starts from the repository root.
`JWT_SECRET` must contain at least 32 characters; `WEBHOOK_SECRET` is also
required. The application exits during startup when either required secret is
missing or invalid. Configure a test-only database for the `TEST_*` variables
before running tests.

Run the test suite:

```powershell
.\mvnw.cmd clean verify
```

### Environment variables

Variable names and purposes are listed here; the table intentionally contains
no credential values. The secret entries in `.env.example` are placeholders;
replace them locally before starting the application.

| Variable | Required / default | Purpose |
|---|---|---|
| `DB_URL` | Required | PostgreSQL JDBC URL for the application database |
| `DB_USERNAME` | Required | Application database user |
| `DB_PASSWORD` | Required | Application database password |
| `DB_POOL_SIZE` | Optional; defaults to 10 | Hikari maximum pool size |
| `TEST_DB_URL` | Required for tests | Isolated PostgreSQL test database JDBC URL |
| `TEST_DB_USERNAME` | Required for tests | Test database user |
| `TEST_DB_PASSWORD` | Required for tests | Test database password |
| `JWT_SECRET` | Required; minimum 32 characters | HS256 token signing and verification |
| `WEBHOOK_SECRET` | Required | HMAC-SHA256 payment webhook verification |
| `PORT` | Optional; defaults to 8080 | HTTP listener port |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Optional as a pair | Seed an initial ADMIN account |
| `EVAL_ENABLED` | Optional; defaults to false | Enable the test-only actor hook |
| `RATE_LIMIT_ENABLED` | Optional; defaults to true | Enable in-process request rate limiting |
| `RATE_LIMIT_AUTH_PER_MINUTE` | Optional; defaults to 30 | Login and registration requests per IP per minute |
| `RATE_LIMIT_ORDERS_PER_MINUTE` | Optional; defaults to 60 | Order creation requests per user per minute |
| `RATE_LIMIT_RIDER_LOCATION_PER_MINUTE` | Optional; defaults to 120 | Rider location requests per rider per minute |
| `RATE_LIMIT_RIDER_LOCATION_BURST` | Optional; defaults to 10 | Rider location token bucket burst capacity |
| `RATE_LIMIT_SUPPORT_PER_MINUTE` | Optional; defaults to 10 | Support requests per user per minute |
| `RATE_LIMIT_DEFAULT_PER_MINUTE` | Optional; defaults to 300 | Other authenticated requests per user per minute |
| `GEMINI_API_KEY` | Optional | Enables Gemini support responses when configured |
| `GEMINI_MODEL` | Optional; application has a default | Gemini model identifier |
| `GEMINI_MODEL_FALLBACK` | Optional | One retry model for main-model 429/5xx responses |
| `SUPPORT_LLM_TIMEOUT_SECONDS` | Optional; defaults to 20 | Gemini request timeout |
| `SUPPORT_PAYMENT_PENDING_MINUTES` | Optional; defaults to 5 | Payment-pending delay threshold |
| `SUPPORT_PREPARING_MINUTES` | Optional; defaults to 20 | Restaurant preparation threshold |
| `SUPPORT_NO_RIDER_MINUTES` | Optional; defaults to 2 | READY without an accepted rider threshold |
| `SUPPORT_RIDER_OFFLINE_SECONDS` | Optional; defaults to 60 | Rider-location freshness threshold for support |
| `SUPPORT_PROMISED_DELIVERY_MINUTES` | Optional; defaults to 45 | Derived promised-time threshold used by delay classification |
| `DISPATCH_RADIUS_KM` | Optional; defaults to 5 | Rider candidate search radius |
| `OFFER_TTL_SECONDS` | Optional; defaults to 30 | Rider offer lifetime |
| `LOCATION_OFFLINE_SECONDS` | Optional; defaults to 60 | Rider location freshness for dispatch |
| `DISPATCH_POLL_MS` | Optional; defaults to 500 | Outbox worker polling delay |
| `DISPATCH_REOFFER_COOLDOWN_SECONDS` | Optional; defaults to 120 | Cooldown before eligible non-rejected riders can be offered again |
| `SCHEDULERS_ENABLED` | Optional; defaults to true | Enable outbox and dispatch lifecycle schedulers |
| `AVERAGE_SPEED_KMH` | Optional; defaults to 20 | ETA speed assumption |
| `PREP_BUFFER_SECONDS` | Optional; defaults to 60 | ETA preparation buffer |
| `SSE_TIMEOUT_MS` | Optional; defaults to 1800000 | SSE connection timeout |

## Test logins

There are no fixed test usernames or passwords. In an isolated local or
evaluation environment, set `EVAL_ENABLED=true` and create test actors with
`POST /api/eval/actors`. The endpoint returns IDs and JWTs for the requested
riders, restaurants, and customers; use those returned tokens as bearer
credentials. The hook is disabled by default and returns 404 when disabled.
Do not enable it on a public production deployment.

```powershell
curl.exe -sS -X POST http://localhost:8080/api/eval/actors `
  -H "Content-Type: application/json" `
  --data-raw '{"riders":1,"restaurants":1,"customers":1,"near":{"lat":37.7749,"lng":-122.4194},"rider_capacity":2}'
```

The response contains generated actor credentials, with this shape:

```json
{
  "riders": [{"id": "<RIDER_ID>", "token": "<RIDER_JWT>", "capacity": 2}],
  "restaurants": [{"id": "<RESTAURANT_ID>", "token": "<RESTAURANT_JWT>"}],
  "customers": [{"id": "<CUSTOMER_ID>", "token": "<CUSTOMER_JWT>"}]
}
```

Use the returned customer token as `Authorization: Bearer <CUSTOMER_JWT>`.
Do not paste tokens into shared logs or commit them. Admin login values, if
configured, come from local environment variables and are intentionally not
included here.

## Rate limiting

Rate limiting is enabled by default. Exemptions include payment webhooks,
evaluation hooks, actuator and API documentation paths, and SSE tracking
connections.

| Request group | Default |
|---|---:|
| Login and registration, per IP | 30/minute |
| `POST /api/orders`, per user | 60/minute |
| Rider location, per rider | 120/minute; burst 10 |
| `POST /api/support/ask`, per user | 10/minute |
| Other authenticated endpoints, per user | 300/minute |

## API overview

All paths below are relative to the service origin. Except for public auth
routes, the payment webhook, health/docs, and the opt-in eval hook, endpoints
require a JWT. OpenAPI includes the Bearer JWT scheme, endpoint-level role
notes, examples, and the standard error envelope.

| Method | Path | Access |
|---|---|---|
| `POST` | `/api/auth/register` | Public; creates CUSTOMER, RESTAURANT, or RIDER |
| `POST` | `/api/auth/login` | Public |
| `GET` | `/api/auth/me` | Any authenticated account |
| `POST` | `/api/orders` | CUSTOMER; required `Idempotency-Key` |
| `GET` | `/api/orders/{id}` | Customer owner, restaurant owner, assigned rider, or ADMIN |
| `POST` | `/api/orders/{id}/status` | Role/ownership depends on transition; see state rules below and `/docs` |
| `GET` | `/api/orders/{id}/track` | Same order visibility as order read; Bearer header or `access_token` query |
| `POST` | `/api/riders/{id}/location` | That RIDER or ADMIN |
| `GET` | `/api/riders/{id}/offers` | That RIDER or ADMIN |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | That RIDER only |
| `POST` | `/api/riders/{id}/offers/{offerId}/reject` | That RIDER only |
| `POST` | `/api/payments/webhook` | Public provider callback; valid `X-Signature` required |
| `POST` | `/api/support/ask` | CUSTOMER for own orders; ADMIN for any order |
| `GET` | `/api/admin/support/delays` | ADMIN |
| `POST` | `/api/eval/actors` | Public test hook only when `EVAL_ENABLED=true`; otherwise 404 |
| `GET` | `/actuator/health` | Public; includes component status without health details |
| `GET` | `/docs` | Public OpenAPI UI |
| `GET` | `/v3/api-docs` | Public raw OpenAPI document |

Order state path is `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, with
cancellation allowed from the permitted pre-delivery states. Payment must be
PAID before restaurant acceptance. The customer may cancel their own PLACED or
ACCEPTED order; the restaurant owner or ADMIN may cancel PLACED, ACCEPTED, or
READY; only the assigned rider or ADMIN may pick up or deliver.

API errors use one envelope:

```json
{"error":{"code":"ILLEGAL_TRANSITION","message":"Order cannot transition from PLACED to READY","details":{}}}
```

## Track an order

The stream starts with a `snapshot`, then sends sequenced `status`,
`location`, and changed-`eta` events. For terminal `DELIVERED` or `CANCELLED`
status, the final status event is sent before the stream closes. Heartbeats
are SSE comments every 15 seconds.

```powershell
curl.exe -N -H "Authorization: Bearer <CUSTOMER_JWT>" `
  "https://<service-host>/api/orders/<ORDER_ID>/track"
```

Browser `EventSource` cannot set an Authorization header; for that client,
provide `?access_token=<JWT>` instead. Avoid exposing tokenized tracking URLs
in logs or shared links.

Example event stream:

```text
id: 1
event: snapshot
data: {"order_id":"<ORDER_ID>","status":"READY","rider":null,"eta_seconds":null}

id: 2
event: status
data: {"order_id":"<ORDER_ID>","status":"PICKED_UP","at":"<ISO-8601 timestamp>"}

id: 3
event: location
data: {"order_id":"<ORDER_ID>","rider_id":"<RIDER_ID>","lat":37.77,"lng":-122.42,"eta_seconds":420,"at":"<ISO-8601 timestamp>"}

id: 4
event: eta
data: {"order_id":"<ORDER_ID>","eta_seconds":390,"at":"<ISO-8601 timestamp>"}
```

The stream events carry monotonically increasing SSE IDs. The event names and
payload schemas are also listed on the `/api/orders/{id}/track` operation in
the OpenAPI UI.

## Test hooks and payment signing

`POST /api/eval/actors` is a test-only hook; enable it only in a test/evaluation
deployment with `EVAL_ENABLED=true`. It accepts `riders`, `restaurants`,
`customers`, `near: {lat, lng}`, and `rider_capacity` (up to 500 of each actor
type), and returns actor IDs and JWTs. `GET /api/riders/{id}/offers` returns
only that rider's current unexpired pending offers.

The public payment endpoint is `POST /api/payments/webhook`. Its expected
signature is:

```text
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(WEBHOOK_SECRET, "<t>.<raw body>")>
```

The signed bytes are the timestamp, a period, and the exact raw HTTP body.
For example, use Node's built-in `crypto` module to sign a body without an
extra package:

```javascript
const crypto = require("node:crypto");
const t = Math.floor(Date.now() / 1000).toString();
const rawBody = '{"id":"evt_example","type":"payment.succeeded","data":{"order_id":"<ORDER_ID>","amount":24.50}}';
const digest = crypto.createHmac("sha256", process.env.WEBHOOK_SECRET)
  .update(`${t}.${rawBody}`, "utf8")
  .digest("hex");
console.log(`t=${t},v1=${digest}`);
```

Use the exact same `rawBody` bytes in the request. The API accepts timestamps
within five minutes, validates the HMAC in constant time, checks the amount
against the order total, and deduplicates events by event ID. A repeated event
returns `{"status":"duplicate"}` without repeating its state change.

## Design decisions

### Preventing double assignment

Dispatch runs from the PostgreSQL transactional outbox, not the HTTP request.
The worker locks the READY order, creates an offer subject to a partial unique
index allowing at most one live PENDING/ACCEPTED offer, and reserves rider
capacity with a conditional database update. Assignment updates are
conditional as well, so concurrent dispatch/accept work is guarded by
PostgreSQL rather than JVM locks.

### Accepting after an offer timeout

Acceptance requires the offer to be PENDING and unexpired according to the
database clock. A late accept returns a conflict (for example
`OFFER_EXPIRED`) even if the periodic expiry sweep has not run yet. Expiration
releases reserved capacity and schedules the next dispatch attempt.

### Location scaling and the 50,000-orders/day target

Each rider location is a single-row upsert; no location history is written.
Dispatch filters on fresh online rows, applies a bounding box, then calculates
Haversine distance. At the target scale, profile real query/write load and
indexes first; PostGIS or Redis GEO are spatial-search options if measurements
show this query is the bottleneck. Redis GEO would add a second system and
consistency/failure handling.

### Idempotency, state machine, and webhook replay protection

Order creation inserts `(customer_id, idempotency_key)` under a unique
constraint in the same transaction as the order. Identical retries return
the same order and a replay header; a changed body under the same key returns
422. State transitions use conditional database updates, with permitted
transitions and actor ownership checked by the service. Webhooks sign the raw
body, use a timestamp tolerance, and persist unique provider event IDs to
prevent repeated side effects.

### PostgreSQL outbox instead of Redis

PostgreSQL stores both application state and queue events. The outbox is
claimed with `FOR UPDATE SKIP LOCKED`; workers update order/offer state and
mark work in transactions, with retry scheduling for failures. This avoids
dual-write gaps and an additional Redis dependency. The trade-off is that
queue throughput and spatial queries share the database and need monitoring
and appropriate indexes.

## AI support

`POST /api/support/ask` uses four typed data tools: `get_order_status`,
`get_rider_tracking`, `get_dispatch_history`, and `list_my_recent_orders`.
Tool calls re-check caller identity and order access. A deterministic
classifier calculates delay reasons from persisted payment, status, dispatch,
and location data. Gemini is optional; when it is unavailable, times out, or
returns no usable tool call for an order question, concise templates use the
same tool results. The model is instructed to answer only from tool data.
Delay reason codes are `NOT_DELAYED`, `PAYMENT_PENDING`,
`RESTAURANT_PREPARING_SLOW`, `NO_RIDER_AVAILABLE`,
`RIDER_OFFERS_EXPIRED`, `RIDER_TRAVEL_DELAY`, `RIDER_OFFLINE`,
`CANCELLED_ORDER`, and `UNKNOWN`.
When `GEMINI_API_KEY` is configured, the in-app support integration sends
requests to Google's Gemini `generateContent` API. The key is sent in a
header, not logged or returned. Local tests use a fake LLM client; they do not
verify a live provider call.

## Testing

The Maven verification suite covers authentication/roles, standard API
errors, order idempotency and state transitions, webhook signature and replay
handling, location/offline behavior, dispatch expiry and reassignment,
capacity limits, and SSE/ETA and support behavior. Concurrency checks include
parallel duplicate order creates, dispatch/accept races, and multi-order
capacity constraints. SSE tests use a real random-port server; the test suite
uses the configured PostgreSQL test database and does not use Testcontainers.

Run all build and tests on Windows with:

```powershell
.\mvnw.cmd clean verify
```

## Simulator

The dependency-free Java 17 simulator creates eval actors, sends rider
location updates, places idempotent orders, signs/replays/forges payment
webhooks, polls and responds to offers, and reports order outcomes and request
latencies. Start the application locally with eval enabled and valid database,
admin, and webhook settings before running the simulator. It intentionally
accepts loopback `BASE_URL` targets only and caps the workload; it is not a
remote production load generator.

Run from the repository root with the environment variables for `BASE_URL`,
`WEBHOOK_SECRET`, `RIDERS`, `ORDERS`, and `DURATION_SECONDS` configured.
After its offer-settlement wait, the simulator drains active work for up to
`DRAIN_SECONDS` (default 60) while continuing rider pings and offer polling:

```text
java scripts/Simulator.java
```

Use `java scripts/Simulator.java --help` for supported options or
`java scripts/Simulator.java --check-config` to validate configuration
without sending requests.

| Simulator result | Result |
|---|---|
| Run settings | 100 riders; 300 orders; 120 seconds; `http://localhost:8081` |
| Orders created | 300 |
| Delivered / cancelled / stuck at end of run | 285 / 0 / 15 |
| Duplicate orders | 0 |
| Orders ever assigned to two riders | 0 |
| Riders ever above capacity | 0 |
| Forged webhooks accepted | 0 |
| Replayed webhooks accepted | 0 |
| Create-order latency p50 / p95 | 15 / 33 ms |
| Location-ping latency p50 / p95 | 11 / 56 ms |
| API/workflow errors | 0 |

## AI usage

AI tools assisted development; the prompt and outcome log is in
[PROMPTS.md](./PROMPTS.md). The optional in-app support integration calls
Google Gemini only when `GEMINI_API_KEY` is configured. Local tests use a fake
LLM client and do not verify a live provider call.

## Assumptions and known limitations

- Deployment is single-instance: the SSE subscriber registry is in memory.
  Scaling to multiple instances requires a shared event bus (for example
  PostgreSQL LISTEN/NOTIFY or Redis pub/sub); Redis is not currently used.
- Persisted order, payment, and dispatch correctness is database-backed; the
  in-process SSE registry is ephemeral.
- ETA is an estimate based on Haversine distance with a road factor and
  configured average speed, not a routing-provider result.
- Promised delivery time for delay classification is derived from order
  creation time plus a configurable threshold; there is no per-order promise
  field yet.
- Eval hooks are public when enabled and should be disabled outside isolated
  evaluation environments.
- The simulator only targets loopback hosts and is intentionally bounded.
- The local simulator run ended with 15 paid orders in `READY` whose offers
  kept expiring while riders were slow. A later rerun with a drain period was
  not completed.

## Future work

Measure workload before changing persistence. Potential next steps are
PostGIS or Redis GEO for spatial lookup, a shared event bus for multi-instance
SSE, batching multiple orders on a rider route, and surge-aware assignment.
