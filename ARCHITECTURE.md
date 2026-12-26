# Architecture

One Spring Boot application with separate modules for auth, orders, payments, locations,
dispatch, tracking and support. It also serves a static demo page at `/`. PostgreSQL holds the facts; Redis holds live rider positions.

```mermaid
flowchart LR
    Clients[Customer, restaurant, rider] --> API[REST API]
    Pay[Payment provider] -->|signed webhook| API
    API --> PG[(PostgreSQL)]
    API -->|location pings| Redis[(Redis GEO)]
    PG -->|dispatch_jobs| Worker[Dispatch worker]
    Worker -->|nearest riders| Redis
    Worker -->|30 s offer| PG
    API -->|SSE| Clients
    API -->|tool calls| AI[Gemini]
```

## Data model

```mermaid
erDiagram
    users ||--o| customers : is
    users ||--o| restaurants : is
    users ||--o| riders : is
    customers ||--o{ orders : places
    restaurants ||--o{ orders : receives
    riders |o--o{ orders : delivers
    orders ||--|{ order_items : contains
    orders ||--o{ order_status_history : records
    orders ||--o{ offers : has
    riders ||--o{ offers : gets
    orders ||--o| dispatch_jobs : queues
    orders ||--o{ payment_events : paid_by
    orders ||--o{ idempotency_keys : created_with
```

## Dispatch

Marking an order READY writes a row to `dispatch_jobs` in the same transaction, so a job cannot
be lost between the two. A worker takes due jobs with `FOR UPDATE ... SKIP LOCKED`, asks Redis
for online riders within 10 km, and offers the order to the nearest one with a free slot.

### No double assignment, no overload

- Offer creation, accept and reject lock the order row first.
- Accept uses conditional updates: the offer must be pending and unexpired, and the order must
  still be READY with no rider. If any step changes no row, the transaction rolls back.
- Unique indexes allow one pending and one accepted offer per order.
- A pending offer holds a capacity slot, and a database check keeps
  `active_orders + pending_offers <= capacity`.

### Accept after the timeout

The update requires `expires_at > clock_timestamp()`, using the database clock. A late accept
gets 409, even if the worker has not yet marked the offer expired.

## Location writes

Each ping is one Redis script that updates the position (GEO) and last-seen time (sorted set).
Only the latest position is kept. Riders silent for 60 seconds are ignored by searches and
removed by a sweeper.

At 10,000 riders pinging every 5 seconds this is 2,000 writes per second (arithmetic, not
tested). Next steps would be more application instances and one GEO key per city or area.

## Trade-offs

| Choice | Benefit | Cost |
|---|---|---|
| Modular monolith | One deployable, simple transactions | Modules cannot scale separately |
| Queue table in PostgreSQL | Job and order change commit together | The worker polls every 500 ms |
| One worker, one job per transaction | Simple and deadlock free | Backlog under load |
| Riders tried one by one | Simple capacity check | Many database calls when nearby riders are full; a suspected cause of slow dispatch, not measured |
| Positions only in Redis | Cheap writes | No location history |
| SSE that checks every second | Simple, one-way updates | Cost grows with viewers |
| Straight-line ETA | No map service needed | Ignores roads and traffic |
| Public eval endpoint behind a flag | Automated tests can create users | When on, anyone can create test users |

## Known gaps

A rider who goes offline after accepting is not reassigned. There is no rate limiting, surge
logic or route batching. Refunds are recorded as needed, not issued.
