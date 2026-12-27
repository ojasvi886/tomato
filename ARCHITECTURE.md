# Tomato Live Backend Architecture

This document describes the implementation and API contract. Current project status and verification are in [PLAN.md](PLAN.md) and [README.md](README.md). The live API docs are at [tomato.services](https://tomato.services/swagger-ui/index.html).

## Goal and deployment shape

Tomato Live is a backend-only, modular Spring Boot application for authenticated orders and payments, asynchronous dispatch, rider locations, live tracking, grounded support, and the three bonus features. The HTTP API and independent dispatch worker use the same application source and Dockerfile, with separate startup configuration. Docker Compose runs them as separate containers locally and on Google Cloud Compute Engine.

```mermaid
flowchart LR
  C[Customer / Restaurant / Rider / Evaluator] <-->|HTTP REST, SSE| API
  subgraph API[Spring Boot API process]
    O[Order and payment modules]
    L[Rider location and offer APIs]
    T[Tracking SSE module]
    S[Grounded support module]
  end
  API -->|business state, order events, dispatch job and outbox| DB[(PostgreSQL: source of truth)]
  API -->|rider GEO writes and rate-limit counters| R[(Redis)]
  W <-->|polls and claims pending outbox and due dispatch jobs| DB
  W -->|GEO candidate lookup and rebuild| R
  W -->|records offers and atomically reserves rider capacity| DB
```

## Stack

- Java 25, Spring Boot, Maven
- PostgreSQL + Flyway: durable business state and concurrency constraints
- Redis: rider GEO index, location-ping throttle windows, and rate-limit counters; latest rider coordinates and `last_seen_at` are stored in PostgreSQL
- Spring Security JWT: customer, restaurant, rider, admin roles
- Spring MVC SSE for `GET /api/orders/{id}/track`
- springdoc OpenAPI UI at `/docs`
- Docker Compose for local and Google Cloud Compute Engine runs

Use PostgreSQL as the authority for assignment, capacity, order/payment state, and worker work records. Redis is an index/cache and must be rebuildable. Do not use Kafka or a multi-service architecture in this three-day build.

## Code layout

The Java packages are under `tomato-live/src/main/java/com/tomato/live/`: `api`, `auth`, `actors`, `orders`, `payments`, `riders`, `tracking`, and `support`. Dispatch worker logic currently lives in the `riders` package alongside rider location and offer APIs.

## Data model

- `actors`: UUID, role, enabled flag, rider capacity and active load, latest coordinates, and last-seen time
- `orders`: UUID, customer, restaurant, status, total in integer minor units, payment state, assigned rider, timestamps
- `order_items`: optional order lines with name, quantity, and unit price in minor units; when supplied, line totals must equal the order total
- Rider location: latest sampled position and timestamp are stored on the actor row; Redis GEO is the fast candidate index
- `dispatch_jobs`: order, next eligible time, attempt number, state; durable async queue records
- `dispatch_offers`: UUID offer id, one or two orders, rider, state, offered/expiry/response times; partial unique indexes prevent duplicate pending offers per order
- `idempotency_records`: key, actor, request hash, and original order id; the response is rebuilt from that order; unique `(actor_id, key)`
- `payment_events`: provider event id, payload hash, processed timestamp; unique provider event id
- `outbox_events`: event id/type/aggregate/payload, created/processed timestamps
- `delivery_batches`: UUID, rider, state, and two order references; the rider's `active_load` holds the combined capacity reservation
- `order_events`: append-only status/location/delay evidence for SSE replay and support answers

Persist money as integer minor units. Use timestamps in UTC. Store evaluator tokens/credentials only as fixtures for that test run; never seed production secrets or commit tokens.

## Auth, errors, and validation

Use signed JWT bearer tokens with `sub` and `role`; authorize every route and verify rider/customer/restaurant ownership. Admin can inspect/support all orders. The eval actor hook issues usable role-specific tokens. Use Spring validation for IDs, coordinates, amounts, quantities, text lengths, and enum values.

Return one error shape everywhere: `{ "error": { "code": "...", "message": "...", "request_id": "..." } }`. Map invalid input to 400, missing/invalid auth to 401, wrong role/ownership to 403, missing resources to 404, illegal transition/expired offer/idempotency mismatch to 409, and rate limit to 429.

## Exact HTTP contract

Keep all test paths and JSON keys exactly as in the brief. Use standard `{id}` path syntax internally.

| Route | Behavior |
| --- | --- |
| `POST /api/orders` | Customer JWT + `Idempotency-Key`; returns `id`, `status`, `total` and payment instructions/state. |
| `POST /api/orders/{id}/status` | Restaurant, assigned rider, or admin transition endpoint, according to lifecycle rules; reject illegal state changes. |
| `POST /api/riders/{id}/location` | Rider JWT matching `{id}`; accepts `lat` and `lng`. The server records the ping timestamp. |
| `POST /api/riders/{id}/offers/{offerId}/accept` | Rider JWT; atomically accept only live offer with capacity. |
| `GET /api/riders/{id}/offers` | Returns `{ "offers": [{ "offer_id": "…", "order_id": "…", "second_order_id": null }] }`; required evaluator keys `offer_id` and `order_id` are present, and `second_order_id` identifies the second order for a batch offer. |
| `GET /api/orders/{id}` | Authorized participant/admin read; JSON includes `id`, `status`, `total`. |
| `GET /api/orders/{id}/track` | Authorized order participant/admin SSE; first send current snapshot, then status/location/ETA updates. |
| `POST /api/payments/webhook` | Verify `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>` over exact raw bytes. |
| `POST /api/support/ask` | Grounded “where is my order?” and “why is it late?” responses plus ops delay classification. |
| `POST /api/eval/actors` | Keep exact hook contract and gate with `EVAL_ACTORS_ENABLED`. |
| `/docs` | OpenAPI UI with route descriptions, bearer-auth requirements, request/response schemas, standard error shape, and SSE event format. |

Eval request: `{"riders":n,"restaurants":n,"customers":n,"near":{"lat":x,"lng":y},"rider_capacity":2}`. Response must expose `riders:[{id,token,capacity}]`, `restaurants:[{id,token}]`, and `customers:[{id,token}]`. Keep the evaluator's default rider capacity field exactly named `capacity`.

## Order lifecycle and payment

Allowed normal transitions: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. The payment webhook is the only path from unpaid `PLACED` to `ACCEPTED`; restaurant cannot accept an unpaid order. A customer may cancel their own unpaid placed order; after payment/acceptance only restaurant/admin policy before pickup applies. Never allow cancellation after delivery. Every transition is transactional, authorized, and emits an order event; READY and payment acceptance also write outbox events. Repeating the same authorized completed transition returns success idempotently; other illegal transitions return 409.

Create order, optional item rows, and idempotency row in one transaction. When item rows are supplied their quantity-price sum must match total. Same key + the same request fields returns the original order; same key + different request fields returns 409. Verify webhook HMAC with constant-time comparison and a configured timestamp window. Dedupe by event id before changing state. Invalid signature, stale timestamp, duplicate event, unknown order, and amount mismatch must not accept the order. Set the evaluator-provided webhook secret in deployment environment configuration; never put its value in git.

## Async dispatch and race safety

When an order becomes `READY`, the API commits the order transition, an `OrderReady` outbox row, and a durable dispatch job in the same transaction. The worker also consumes pending outbox rows with `FOR UPDATE SKIP LOCKED`; for `OrderReady`, it idempotently inserts the job if it is missing, then marks the event processed. It acknowledges `OrderAccepted` events without creating dispatch work. The worker separately polls and claims due jobs with PostgreSQL `FOR UPDATE SKIP LOCKED`, so dispatch never runs inside the HTTP request and multiple worker instances can share work safely. Worker operations are idempotent and recover after restart.

1. Rebuild fresh Redis GEO members from PostgreSQL on worker cycles, remove stale members, query Redis GEO for nearby candidates, filter pings older than 60 seconds and riders without a free capacity slot; recheck candidates against PostgreSQL.
2. Rank candidates by dispatch score and offer to one rider at a time, for 30 seconds. An unexpired pending offer blocks a duplicate offer to that rider. When an offer expires, the job becomes eligible on the next worker poll and can reconsider riders who are eligible again. If no candidate is eligible, record a no-rider delay reason and apply exponential retry backoff, capped at 60 seconds.
3. Rider acceptance locks the offer row. It conditionally claims the still-unassigned ready order and increments rider active load only when `active_load + order_count <= capacity`, all in one transaction. Any failed condition rolls back all writes. Expiry marks only offers whose deadline has passed.
4. On delivery or cancellation, recalculate the rider's active load from their remaining READY and PICKED_UP orders. Unique constraints, row locks, conditional updates, and idempotency make retries safe.

Correctness guarantees: at most one assigned rider per order; no rider can exceed capacity, including existing batch reservations; late acceptance returns 409; no double increment/decrement; Redis never grants assignment authority. Test concurrent accept/expire, two orders competing for the last rider slot, and duplicate worker delivery.

## Location, presence, tracking, and ETA

Accept rider pings every five seconds. Validate latitude/longitude, update Redis GEO and rider `last_seen_at`, and persist the latest location to PostgreSQL. Online means last ping is no more than 60 seconds old. The location endpoint updates Redis GEO directly; the worker rebuilds the complete GEO index for recovery every `DISPATCH_GEO_REBUILD_INTERVAL_SECONDS` (60 seconds by default) and removes stale riders during that rebuild. Candidate queries also enforce the 60-second database timestamp cutoff, so stale Redis members cannot be assigned. Return last known position with timestamp, never treat stale location as live.

Lifecycle transitions publish `status` events; after assignment, rider pings publish `location` and `eta` events to order subscribers. Dispatch acceptance itself is reflected in the tracking snapshot and subsequent rider pings. SSE sends a snapshot at connect, then named `status`, `location`, `eta`, and `delay` events, heartbeats, and supports reconnect using event ids. On location ping, recompute ETA from haversine distance and configurable average speed; explicitly label as an estimate. Before assignment, say rider not assigned and omit numeric ETA.

Tracking events are persisted in `order_events` with a monotonically increasing database ID per row. `Last-Event-ID` replays later rows on reconnect. The stream emits a snapshot immediately and polls for new durable events, so a process restart does not discard the replay history. ETA currently uses a conservative 25 km/h estimate and is omitted when rider coordinates are missing or stale.

## Bonus features

### Batching: up to two orders on one route

Implement conservative batching only for two READY orders from the same restaurant, created no more than ten minutes apart, with nearby drop-offs and a rider whose remaining capacity is at least the combined order load. Accepted batches are persisted in `delivery_batches`; the first stop is the drop-off closest to the restaurant. Reserve both slots atomically and issue one offer referencing the batch while each order remains individually addressable and trackable. Rider accept assigns both orders together or neither. If batch conditions fail, fall back to single-order dispatch. Never batch an already offered/assigned order.

### Surge-aware assignment

Compute a transparent numeric score from distance and rider idle time. When ready orders per online free rider in a 0.1-degree latitude/longitude grid cell exceed a threshold, apply a configurable multiplier to distance and expose pressure and surge activation in dispatch logs. `SURGE_WEIGHT` configures the distance multiplier and `SURGE_PRESSURE_THRESHOLD` controls activation. The grid size is fixed in the current implementation. Do not change customer price; no unverified surge pricing. Stable tie-break by rider UUID makes tests deterministic.

### Rate limiting

Use Redis-backed fixed-window limits for evaluator actor creation, order creation, rider pings, support asks, and payment webhooks. Make limits env-configurable and return 429 in standard error format with `Retry-After`. Health and docs are exempt. Keep webhook idempotency independent of rate limiting.

The current implementation uses Redis fixed one-minute windows keyed by the authenticated actor for bearer-token routes and source address for public eval/webhook routes. Defaults are 30 order creates per customer, 30 location pings per rider, 20 support asks per actor, 10 eval attempts per source, and 300 webhooks per source per minute. Configure with `RATE_LIMIT_ORDERS_PER_MINUTE`, `RATE_LIMIT_LOCATION_PER_MINUTE`, `RATE_LIMIT_SUPPORT_PER_MINUTE`, `RATE_LIMIT_EVAL_PER_MINUTE`, and `RATE_LIMIT_WEBHOOK_PER_MINUTE`. No login endpoint exists; eval actor creation is the only unauthenticated actor-creation route.

## Grounded support / AI

Support checks customer/order authorization before reading facts. With `OPENROUTER_API_KEY` configured, it calls the OpenAI-compatible OpenRouter chat completions API using `OPENROUTER_MODEL` (default `openrouter/free`). The model can select only `get_order_status`, `get_latest_rider_location`, and `get_delay_evidence`; backend code supplies only facts already fetched for that authorized order. The model cannot query the database or change order state. A concise answer is requested from the tool result. Provider errors, timeouts, invalid tool calls, or missing credentials use the deterministic local response. The default timeout is eight seconds per provider request. `toolsUsed` reports the selected model tool when the model path succeeds and the deterministic helper names on fallback. Tests mock tool calls and provider failure; a local live smoke test has successfully used the free router.

## Google Cloud Compute Engine deployment

The GCE demo runs the Compose stack plus Caddy installed as a VM system service. Caddy serves `tomato.services` over HTTPS and reverse-proxies to the API on port 8080. The public API docs are at `https://tomato.services/swagger-ui/index.html`; health is at `https://tomato.services/actuator/health`. The direct VM endpoint `http://35.207.209.140:8080` remains available. Live checks confirmed the HTTPS docs and health endpoint, evaluator actor hook, signed payment flow, batching, rate limiting, and the 300-order/100-rider dispatch simulation. See [README.md](README.md) for verification details.

The Compose deployment has four services: API, worker, PostgreSQL, and Redis. Caddy is managed separately by systemd and is not part of Compose. The VM firewall allows HTTP and HTTPS for certificate issuance and public TLS traffic; PostgreSQL and Redis should remain private. PostgreSQL data uses a persistent Docker volume; scheduled backups are disabled for this demo. JWT, database, and OpenRouter secrets live in the VM's untracked `.env`. `EVAL_ACTORS_ENABLED=true` is enabled for evaluator testing. Compose applies per-container memory limits and `restart: unless-stopped` policies. The Google Cloud VM and its resources may incur charges; Caddy and its automatically managed certificate have no separate fee.

The project has a monthly budget alert, which notifies but does not cap spending.

## Key trade-offs

- PostgreSQL enforces correctness; Redis speeds nearby queries and short-lived counters.
- One codebase with separate API and worker processes is small enough for three days but survives worker restarts through durable dispatch jobs.
- Sequential offers prioritize simple single-winner correctness; batch is deliberately conservative and atomic.
- ETA is an explicit estimate; support classifies observable delay evidence and never fabricates status.
- GCE pricing, quotas, VM availability, network egress, and disk costs depend on the selected project, region, and configuration.
