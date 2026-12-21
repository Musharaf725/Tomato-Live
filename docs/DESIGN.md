# Design

## Architecture
```mermaid
flowchart LR
  C[Clients / Tests] --> API[REST API + JWT]
  API --> PG[(PostgreSQL)]
  API -->|location pings| R[(Redis GEO)]
  API -->|order READY, after commit| Q[Redis Stream]
  Q --> D[Dispatch Worker]
  D --> R
  D --> PG
  D -->|events| P[Redis pub/sub]
  API -->|status, location| P
  P --> T[SSE Tracking + ETA]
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
  participant Q as Redis Stream
  participant W as Worker
  participant DB as PostgreSQL
  participant R as Rider
  Q->>W: order READY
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
Latest position in Redis GEO, last-seen time in a sorted set.
Riders silent for 60 seconds are marked offline and excluded from search.