# Architecture

Tomato Live is a Java 17 / Spring Boot application organized by module. PostgreSQL
stores application data, rider locations, offers, and the transactional outbox.
Flyway owns schema changes. The deployment is intentionally single-instance for
live SSE tracking; persisted order and dispatch correctness is database-backed.

## Runtime architecture

```mermaid
flowchart LR
    Client[Clients] -->|HTTP + JWT| Filter[Security and rate-limit filters]
    Filter --> API[Module API controllers]
    API --> Service[Module services]
    Service -->|transactions| PG[(PostgreSQL)]
    Service -->|ORDER_READY / ORDER_CANCELLED| Outbox[(Outbox table)]
    Scheduler[Dispatch scheduler] --> Worker[Outbox processor]
    Scheduler -->|recovery sweeps| Dispatch[Dispatch service]
    Outbox --> Worker
    Worker --> Dispatch
    Dispatch -->|offers and capacity| PG
    Rider[Rider app] -->|location pings / offer actions| API
    Provider[Payment provider] -->|signed webhook| API
    Service -->|events after commit| Listener[Tracking event listener]
    Listener --> Registry[In-process SSE registry]
    Registry -->|SSE| Client
    Support[Support API and typed tools] --> PG
    Support -. optional configured request .-> Gemini[Gemini generateContent]
```

Dispatch is asynchronous: the HTTP request that moves an order to `READY`
commits an outbox event; it does not select or reserve a rider. The scheduler
also recovers ready orders without a live offer and expires offers/offlines
stale riders.

## Data model

The following tables are created or changed by Flyway migrations V1–V5:

| Table | Purpose and key relationships |
|---|---|
| `users` | Account identity, unique email, password hash, and role (`customer`, `restaurant`, `rider`, `admin`). |
| `riders` | Rider profile and capacity; its primary key references `users.id`. `active_count` is constrained to capacity. |
| `restaurants` | Restaurant coordinates; its primary key references `users.id`. |
| `orders` | Customer, restaurant, optional assigned rider, state, payment state, total, and delivery coordinates; actor IDs reference `users.id`. |
| `order_items` | Item lines owned by an order, with quantity and unit price. |
| `order_status_history` | Append-only order transition history and optional actor reference. |
| `idempotency_keys` | Customer/key primary key, request hash, and unique reference to the created order. |
| `payment_events` | Unique provider event IDs, order, amount, and receive time; deduplicates webhook side effects. |
| `outbox_events` | Transactional work items with aggregate ID, payload, processed time, attempts, and retry time. |
| `rider_locations` | One latest location row per rider with online flag and freshness timestamp. |
| `dispatch_offers` | Historical offer attempts referencing an order and rider. A partial unique index allows at most one `PENDING` or `ACCEPTED` offer per order. V5 permits historical re-offers to the same rider. |

```mermaid
erDiagram
    USERS ||--o| RIDERS : profile
    USERS ||--o| RESTAURANTS : profile
    USERS ||--o{ ORDERS : customer
    USERS ||--o{ ORDERS : restaurant
    USERS o|--o{ ORDERS : assigned_rider
    ORDERS ||--|{ ORDER_ITEMS : contains
    ORDERS ||--o{ ORDER_STATUS_HISTORY : records
    USERS ||--o{ IDEMPOTENCY_KEYS : owns
    ORDERS o|--o| IDEMPOTENCY_KEYS : replay_target
    ORDERS ||--o{ PAYMENT_EVENTS : paid_by
    ORDERS ||--o{ DISPATCH_OFFERS : offered_for
    RIDERS ||--o| RIDER_LOCATIONS : latest_position
    RIDERS ||--o{ DISPATCH_OFFERS : receives
```

`outbox_events.aggregate_id` is an order UUID but is not declared as a foreign
key. `riders.lat/lng` are profile coordinates; the dispatch freshness query uses
the current row in `rider_locations`.

## Request and event flows

### Create order

1. A customer sends `POST /api/orders` with a JWT and `Idempotency-Key`.
2. `OrderService` stores the customer/key and request hash in the same
   transaction as the order and item rows. The server calculates the total.
3. A matching retry returns the existing order. Reusing the key with a
   different request returns `422`; a new request creates a `PLACED`, unpaid
   order.

### Payment webhook

1. The provider sends `POST /api/payments/webhook` with the raw body and
   `X-Signature: t=...,v1=...`.
2. The service verifies HMAC-SHA256 over timestamp plus exact raw body, enforces
   a five-minute timestamp window, validates the amount, and inserts the
   provider event ID.
3. A duplicate event ID has no repeated side effect. A valid success marks a
   non-cancelled order paid; a `PLACED` order advances to `ACCEPTED` and records
   history. The restaurant can then mark it `READY`.

### Dispatch

1. The restaurant's `ACCEPTED` → `READY` transition writes `ORDER_READY` to the
   outbox in the same transaction.
2. The scheduled outbox processor claims available rows with
   `FOR UPDATE SKIP LOCKED` and invokes dispatch after the creating transaction
   has committed. A scheduled recovery scan also retries ready orders lacking
   a live offer.
3. Dispatch locks the order, rejects work if it is not `READY`, already
   assigned, or already has a live offer, then searches fresh online riders
   within the configured radius in nearest-first order.
4. It reserves capacity with a conditional database update and creates a
   `PENDING` offer with an expiry time. The partial unique index and database
   checks protect against concurrent dispatch and capacity overrun.

### Accept and late accept

1. A rider lists pending offers with `GET /api/riders/{id}/offers` and accepts
   via `POST /api/riders/{id}/offers/{offerId}/accept`.
2. The service locks the order, verifies offer ownership and current state,
   conditionally accepts the unexpired offer, and conditionally assigns the
   order to that rider. Capacity was reserved when the offer was created.
3. An already accepted offer is idempotent. If the offer is past its expiry,
   acceptance returns `409 OFFER_EXPIRED` even if the background expiry sweep
   has not yet run. The sweep expires it, releases capacity, and queues another
   dispatch attempt.

### Live tracking

1. An authorized customer, restaurant, assigned rider, or admin opens
   `GET /api/orders/{id}/track` with a bearer JWT (or `access_token` for browser
   EventSource).
2. The server sends a snapshot, then sequenced status, assignment, location, and
   changed-ETA events. Heartbeats are sent every 15 seconds; terminal status
   closes the stream.
3. Tracking events are consumed after the source transaction commits. The
   in-process registry indexes subscribers by order and rider; location
   broadcasts are throttled to one per second per order.

## Trade-offs

- **PostgreSQL outbox instead of Redis:** Order changes and work enqueueing
  commit atomically, and PostgreSQL remains the only persistence/queue system.
  Queue throughput and spatial queries share the database and must be monitored.
- **In-process SSE registry (single instance):** Simple, low-overhead fan-out
  with no extra infrastructure. Subscribers are not shared across instances;
  scaling out needs a shared event bus.
- **Simple ETA:** Haversine distance, a 1.3 road factor, configured average
  speed, and a preparation buffer are inexpensive and deterministic, but do
  not account for road networks or live traffic.
- **Per-instance rate limiting:** In-process token buckets avoid a service
  dependency, but limits are not coordinated between instances. Multi-instance
  limits need a shared store such as Redis.
- **Nearest-first offers:** Assignment is understandable and deterministic.
  It does not optimize batching, surge, rider quality, or route-wide efficiency;
  riders are considered sequentially as offers expire or are rejected.

## What I would do next

- Measure dispatch query latency, outbox lag, offer expiry, and assignment time
  under representative load; add indexes or PostGIS if measurements justify it.
- Add a shared event bus and shared rate-limit store before deploying multiple
  instances.
- Evaluate a routing/traffic provider for ETA and gather production ETA error
  measurements.
- Add operational alerts for outbox retries, long-lived `READY` orders, and
  rider-location freshness.
