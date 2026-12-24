# Design

## Architecture
```mermaid
flowchart LR
  C[Clients / Tests] --> API[REST API + JWT]
  API --> PG[(PostgreSQL)]
  API -->|transactional outbox| Q[PostgreSQL outbox]
  Q --> D[Dispatch Worker]
  D --> PG
  API -->|events after commit| T[SSE Tracking + ETA]
```

## Order states
```mermaid
stateDiagram-v2
  [*] --> PLACED
  PLACED --> ACCEPTED: payment succeeded
  ACCEPTED --> READY
  READY --> PICKED_UP
  PICKED_UP --> DELIVERED
  PLACED --> CANCELLED
  ACCEPTED --> CANCELLED
  READY --> CANCELLED
```
Customer may cancel in PLACED or ACCEPTED. Restaurant and admin may cancel before PICKED_UP.

## Dispatch
```mermaid
sequenceDiagram
  participant Q as PostgreSQL outbox
  participant W as Worker
  participant DB as PostgreSQL
  participant R as Rider
  Q->>W: claim with FOR UPDATE SKIP LOCKED
  W->>DB: reserve capacity + create offer (one transaction)
  R->>DB: accept (via API)
  W->>DB: on expiry, release capacity and offer next rider
```
- Capacity is reserved when the offer is created, with a conditional update
  (`active_count < capacity`), and released on expiry, rejection, cancellation or delivery.
- A partial unique index allows one PENDING or ACCEPTED offer per order.
  Historical offers can repeat for the same rider/order after expiration or
  cancellation; rejected riders are skipped permanently for that order, and
  recently offered riders are skipped for
  `DISPATCH_REOFFER_COOLDOWN_SECONDS` (default 120 seconds).
- Accept succeeds only if the offer is PENDING and not expired, otherwise 409.
- Offer expiry is stored in PostgreSQL, so restarts do not lose timeouts.
- A periodic sweep re-queues READY orders that have no live offer.
- Candidate selection filters riders whose `active_count` has reached capacity;
  the conditional capacity reservation remains the concurrency safety check.
- Expiration, rejection, cancellation, and capacity release follow one lock
  order: order row, offer row(s), then rider row. Offer-expiry comparisons use
  PostgreSQL `clock_timestamp()` so a long transaction cannot accept a stale
  offer based on its transaction start time.
- Dispatch runs only from the transactional outbox worker or scheduled
  recovery sweeper, never in an HTTP request.

The database-backed dispatch guarantees are:
1. A conditional capacity update reserves a slot only when `active_count <
   capacity`; releases are guarded so the count cannot become negative.
2. A partial unique index permits at most one PENDING or ACCEPTED offer for
   an order, including across concurrent application instances.
3. Dispatch locks the READY order before creating an offer, and rider
   assignment is conditional on the order still having no rider.
4. Candidate selection requires an online, fresh location and uses a
   bounding box followed by Haversine distance; the periodic offline sweep
   is cleanup, not a correctness dependency.

## Locations
Store the latest position in one PostgreSQL row per rider, updated with a
single upsert statement and a last-seen timestamp. This keeps writes bounded
to one indexed row per rider, with no location history or read-before-write.
Riders silent for 60 seconds are marked offline and excluded from search;
candidate queries independently filter by freshness.

At around 50,000 orders per day, profile the candidate query and location
write load before changing infrastructure. Bounding-box plus Haversine
search and ordinary B-tree indexes may become a query bottleneck as the active
rider set grows. PostGIS is a PostgreSQL-native next step for indexed spatial
search without splitting location data from transactional state. Redis GEO
is another option for very high-frequency ephemeral location updates, but
would add a second system and require explicit freshness, synchronization,
and failure semantics; it is not part of the current PostgreSQL-only design.

## Live tracking and ETA
`GET /api/orders/{id}/track` is an authenticated SSE stream. It accepts a
bearer token in the `Authorization` header or the `access_token` query
parameter for browser `EventSource` clients. The stream starts with a
snapshot, then sends sequenced status, location, and changed-ETA events;
terminal order status closes the stream. Heartbeats are comments every
15 seconds, and the emitter timeout is environment-configurable.

Tracking notifications are published as Spring application events and
consumed only after commit. A single-instance in-memory registry tracks
subscribers by order and rider, so a location ping performs no database read
when nobody is watching that rider. Location broadcasts are throttled to one
per second per order. The registry is ephemeral and does not determine order,
dispatch, or location persistence correctness.

ETA uses Haversine distance with a 1.3 road factor and configured average
speed. ACCEPTED estimates rider-to-restaurant-to-delivery plus the preparation
buffer; READY uses the same route without preparation time; PICKED_UP estimates
only rider-to-delivery. Active ETAs are rounded up and have a 60-second
minimum; without an assigned rider or required coordinates the ETA is null.

This tracking registry is intentionally single-instance. Scaling the
application to multiple instances requires a shared event bus, such as
PostgreSQL LISTEN/NOTIFY or Redis pub/sub, so a rider ping received by one
instance reaches subscribers connected to another. Redis is not used by the
current deployment.

## AI order support
`POST /api/support/ask` is available to customers and admins. Customers can
query only their own orders; admins can query any order. If no order is
specified, support selects the caller's most recent active order and does not
guess when none exists. Typed support tools re-check identity and order
visibility on every invocation and provide order status/history, rider
tracking and ETA, dispatch history, and recent orders.

Delay reasons are classified deterministically from persisted order, payment,
dispatch, and rider-location data. The optional Gemini integration uses the
`generateContent` REST API with function declarations and sends its API key
only in the `x-goog-api-key` header. The model is instructed to rely on tool
results only; tool execution is bounded to four rounds. Missing credentials,
timeouts, model errors, and unusable model responses use concise templates
based on the same tools. A configured fallback model is tried once for HTTP
429 and 5xx responses.

The promised delivery time currently has no dedicated database field. The
classifier derives it as `created_at + SUPPORT_PROMISED_DELIVERY_MINUTES`
(default 45 minutes); changing this assumption requires an explicit product
decision and, if promises become per-order, a schema migration.

## Rate limiting
Servlet requests are rate-limited after bearer authentication with in-process
token buckets. Authenticated requests are keyed by JWT subject; public login
and registration requests use the remote address after Spring's forwarded
header handling. Idle buckets are evicted. Limits are configurable through
environment variables and can be disabled with `RATE_LIMIT_ENABLED`.

Buckets are local to each application instance, so limits are not shared
between instances. Multi-instance deployments require a shared store such as
Redis for consistent token accounting.

## Persistence and events
- PostgreSQL is the only persistence and queue technology; Redis is not used.
- Queue work is represented by transactional outbox rows, claimed with
  `FOR UPDATE SKIP LOCKED`; an outbox message is only visible after its
  creating transaction commits.
- SSE receives in-process events published after the database transaction
  commits. Persisted state remains authoritative across restarts; the SSE
  subscriber registry is process-local and requires a shared bus when scaling
  out.
- Payment webhooks verify the HMAC over the exact raw request bytes. A unique
  event ID prevents duplicate side effects.

## Deployment
The production image is a two-stage Java 17 build and runs the packaged
application as a non-root user. The server binds to Render's `PORT`, Hikari
uses an environment-configurable maximum pool size and a 10-second connection
timeout, and health responses expose component status without health details.
JWT and webhook secrets are required at startup; the JWT key must contain at
least 32 characters. Flyway applies schema changes on each startup, and admin
seeding is idempotent for an existing admin account.

Production currently runs one application instance because live SSE
subscribers are held in process memory. Forwarded headers are interpreted by
Spring, and the tracking response sets `X-Accel-Buffering: no` while emitting
15-second heartbeats to prevent proxy buffering and idle timeouts.

The dependency-free Java 17 simulator is a local integration/load tool. It
only accepts loopback `BASE_URL` values and limits actor/order counts, so it
cannot be used to generate load against a remote deployment.