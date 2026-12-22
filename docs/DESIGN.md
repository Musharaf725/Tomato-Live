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
- Accept succeeds only if the offer is PENDING and not expired, otherwise 409.
- Offer expiry is stored in PostgreSQL, so restarts do not lose timeouts.
- A periodic sweep re-queues READY orders that have no live offer.

## Locations
Store the latest position in one PostgreSQL row per rider, updated with an
upsert and a last-seen timestamp. Riders silent for 60 seconds are marked
offline and excluded from search.

## Persistence and events
- PostgreSQL is the only persistence and queue technology; Redis is not used.
- Queue work is represented by transactional outbox rows, claimed with
  `FOR UPDATE SKIP LOCKED`; an outbox message is only visible after its
  creating transaction commits.
- SSE receives in-process events published after the database transaction
  commits. Persisted state remains authoritative across instances and restarts.
- Payment webhooks verify the HMAC over the exact raw request bytes. A unique
  event ID prevents duplicate side effects.