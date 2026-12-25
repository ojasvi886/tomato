# Tomato Live Backend Architecture

## Goal and deployment shape

Build a backend-only, modular Spring Boot application for the complete hackathon contract: authenticated orders and payments, asynchronous dispatch, rider locations, live tracking, grounded support, and all three bonus features. Keep one deployable application with clear modules. Run the HTTP API and independent dispatch worker process from the same code/image on one OCI Always Free VM. The worker is a separate process/container, not code executed in an HTTP request.

```mermaid
flowchart LR
  C[Customer / Restaurant / Rider / Evaluator] -->|HTTPS REST| API[Spring Boot API]
  C <-->|SSE| API
  API --> DB[(PostgreSQL: source of truth)]
  API --> R[(Redis: GEO, presence, rate limits)]
  API --> O[(Transactional outbox)]
  O --> W[Dispatch worker process]
  W --> R
  W --> DB
  W -->|status/location events| API
  API --> S[Grounded support tools]
```

## Stack

- Java 25, Spring Boot, Maven
- PostgreSQL + Flyway: durable business state and concurrency constraints
- Redis: rider GEO index, latest ping/presence, rate limit counters, short-lived worker coordination
- Spring Security JWT: customer, restaurant, rider, admin roles
- Spring MVC SSE for `GET /api/orders/{id}/track`
- springdoc OpenAPI UI at `/docs`
- Docker Compose for local and OCI runs; Linux ARM64-compatible images for OCI Ampere

Use PostgreSQL as the authority for assignment, capacity, order/payment state, and worker work records. Redis is an index/cache and must be rebuildable. Do not use Kafka or a multi-service architecture in this three-day build.

## Modules

```text
api/shared       routing, DTO validation, auth, error format, request IDs
actors           eval fixture creation and JWT issuance
orders           idempotency, order state machine, customer/restaurant reads
payments         HMAC webhook verification and event deduplication
riders           location ingestion, presence, offer inbox
dispatch         outbox worker, candidate ranking, offers, expiry, acceptance
tracking         SSE snapshots/events and ETA
support          intent classification, grounded tool calls, delay classification
```

## Data model

- `users`: UUID, role, enabled flag; actor/profile tables for restaurants, customers, riders
- `riders`: capacity, active load, online flag, latest location time; a rider may hold at most one active delivery slot per capacity unit
- `orders`: UUID, customer, restaurant, status, total in integer minor units, payment state, assigned rider, timestamps, optional batch id
- `order_items`: optional order lines with name, quantity, and unit price in minor units; when supplied, line totals must equal the order total
- `rider_locations`: latest sampled position, timestamp; Redis GEO remains the fast latest-position index
- `dispatch_jobs`: order, next eligible time, attempt number, state; durable async queue records
- `dispatch_offers`: UUID offer id, order, rider, state, offered/expiry/response times, score/distance, generation; unique constraints prevent duplicate active offers
- `idempotency_records`: key, actor, request hash, order id/response; unique `(actor_id, key)`
- `payment_events`: provider event id, payload hash, processed timestamp; unique provider event id
- `outbox_events`: event id/type/aggregate/payload, created/processed timestamps
- `delivery_batches`: UUID, rider, state; at most two eligible orders, route order and combined capacity reservation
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
| `POST /api/orders/{id}/status` | Restaurant/admin transition endpoint; reject illegal state changes. |
| `POST /api/riders/{id}/location` | Rider JWT matching `{id}`; accepts lat/lng and ping time. |
| `POST /api/riders/{id}/offers/{offerId}/accept` | Rider JWT; atomically accept only live offer with capacity. |
| `GET /api/riders/{id}/offers` | Exact shape `{ "offers": [{ "offer_id": "…", "order_id": "…" }] }`. |
| `GET /api/orders/{id}` | Authorized participant/admin read; JSON includes `id`, `status`, `total`. |
| `GET /api/orders/{id}/track` | Customer-authorized SSE; first send current snapshot, then status/location/ETA updates. |
| `POST /api/payments/webhook` | Verify `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>` over exact raw bytes. |
| `POST /api/support/ask` | Grounded “where is my order?” and “why is it late?” responses plus ops delay classification. |
| `POST /api/eval/actors` | Keep exact hook contract and gate with `EVAL_ACTORS_ENABLED`. |
| `/docs` | OpenAPI UI with route descriptions, bearer-auth requirements, request/response schemas, standard error shape, and SSE event format. |

Eval request: `{"riders":n,"restaurants":n,"customers":n,"near":{"lat":x,"lng":y},"rider_capacity":2}`. Response must expose `riders:[{id,token,capacity}]`, `restaurants:[{id,token}]`, and `customers:[{id,token}]`. Keep the evaluator's default rider capacity field exactly named `capacity`.

## Order lifecycle and payment

Allowed normal transitions: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. The payment webhook is the only path from unpaid `PLACED` to `ACCEPTED`; restaurant cannot accept an unpaid order. A customer may cancel their own unpaid placed order; after payment/acceptance only restaurant/admin policy before pickup applies. Never allow cancellation after delivery. Every transition is transactional, authorized, and emits an order event; READY and payment acceptance also write outbox events. Repeating the same authorized completed transition returns success idempotently; other illegal transitions return 409.

Create order, optional item rows, and idempotency row in one transaction. When item rows are supplied their quantity-price sum must match total. Same key + same normalized request returns original order; same key + different normalized request returns 409. Verify webhook HMAC with constant-time comparison and a configured timestamp window. Dedupe by event id before changing state. Invalid signature, stale timestamp, duplicate event, unknown order, and amount mismatch must not accept the order. Set the evaluator-provided webhook secret in deployment environment configuration; never put its value in git.

## Async dispatch and race safety

When order becomes `READY`, commit `OrderReady` outbox/dispatch job in the same transaction. The worker consumes pending outbox rows with `FOR UPDATE SKIP LOCKED`, ensures the durable dispatch job exists, and marks handled events processed. It then polls/claims due jobs with PostgreSQL `FOR UPDATE SKIP LOCKED`, so no in-request dispatch and multiple worker instances can share work safely. Worker operations are idempotent and recover after restart.

1. Rebuild fresh Redis GEO members from PostgreSQL on worker cycles, remove stale members, query Redis GEO for nearby candidates, filter pings older than 60 seconds and riders without a free capacity slot; recheck candidates against PostgreSQL.
2. Rank candidates by dispatch score and offer to one rider at a time, for 30 seconds. If no answer, expire that offer and try the next rider until radius/candidate limit is exhausted; then schedule retry with backoff and record no-rider delay reason.
3. Rider accept and expiry lock/check the same offer/order rows. Acceptance conditionally changes pending/unexpired offer to accepted, claims the still-unassigned ready order, and increments rider active load only when `active_load < capacity`, all in one transaction. Any failed condition rolls back all writes.
4. On pickup/delivery/cancel, decrement reserved load once. Unique constraints, row locks, conditional updates, and idempotency make retries safe.

Correctness guarantees: at most one assigned rider per order; no rider can exceed capacity, including existing batch reservations; late acceptance returns 409; no double increment/decrement; Redis never grants assignment authority. Test concurrent accept/expire, two orders competing for the last rider slot, and duplicate worker delivery.

## Location, presence, tracking, and ETA

Accept rider pings every five seconds. Validate latitude/longitude, update Redis GEO and rider `last_seen_at` efficiently, and persist the latest or sampled location to PostgreSQL. Online means last ping is no more than 60 seconds old. Expire stale presence in worker/scheduled cleanup. Return last known position with timestamp, never treat stale location as live.

After assignment, publish rider location/status events to order subscribers. SSE sends a snapshot at connect, then named `status`, `location`, `eta`, and `delay` events, heartbeats, and supports reconnect using event ids. On location ping, recompute ETA from haversine distance and configurable average speed; explicitly label as an estimate. Before assignment, say rider not assigned and omit numeric ETA.

Tracking events are persisted in `order_events` with a monotonically increasing database ID per row. `Last-Event-ID` replays later rows on reconnect. The stream emits a snapshot immediately and polls for new durable events, so a process restart does not discard the replay history. ETA currently uses a conservative 25 km/h estimate and is omitted when rider coordinates are missing or stale.

## Bonus features (planned and required in this build)

### Batching: up to two orders on one route

Implement conservative batching only for two READY orders from the same restaurant with nearby drop-offs, compatible timing, and a rider whose remaining capacity is at least the combined order load. Accepted batches are persisted in `delivery_batches`; the first stop is the drop-off closest to the restaurant. Reserve both slots atomically and issue one offer referencing the batch while each order remains individually addressable and trackable. Rider accept assigns both orders together or neither. If batch conditions fail, fall back to single-order dispatch. Never batch an already offered/assigned order.

### Surge-aware assignment

Compute a transparent integer score from distance, rider idle time, and local ready-order pressure. When ready orders per online free rider in a configured geo cell exceed a threshold, apply a configurable surge weight/priority to the job and expose the reason in dispatch logs/ops classification. `SURGE_WEIGHT` configures the distance multiplier and `SURGE_PRESSURE_THRESHOLD` controls activation. Do not change customer price; no unverified surge pricing. Stable tie-break by rider UUID makes tests deterministic.

### Rate limiting

Use Redis-backed token bucket/fixed-window limits for login/eval, order creation, rider pings, support asks, and payment webhook. Make limits env-configurable and return 429 in standard error format with `Retry-After`. Exempt health/docs or use generous limits. Keep webhook idempotency independent of rate limiting.

The current implementation uses Redis fixed one-minute windows keyed by the authenticated actor for bearer-token routes and source address for public eval/webhook routes. Defaults are 30 order creates per customer, 30 location pings per rider, 20 support asks per actor, 10 eval attempts per source, and 300 webhooks per source per minute. Configure with `RATE_LIMIT_ORDERS_PER_MINUTE`, `RATE_LIMIT_LOCATION_PER_MINUTE`, `RATE_LIMIT_SUPPORT_PER_MINUTE`, `RATE_LIMIT_EVAL_PER_MINUTE`, and `RATE_LIMIT_WEBHOOK_PER_MINUTE`. No login endpoint exists; eval actor creation is the only unauthenticated actor-creation route.

## Grounded support / AI

Implement actual internal tool calls, not free-form status generation: `getOrderForCustomer(orderId, customerId)`, `getLatestRiderLocation(orderId)`, `getOrderTimeline(orderId)`, and `classifyDelay(orderId)`. A small intent parser routes the two required questions. Answers use only tool-returned fields; missing/unauthorized order, missing rider, or no location produces an explicit unknown/no-update answer. Delay classification returns a category and evidence: payment pending, restaurant preparation overdue, dispatch waiting/no eligible rider, rider travel/stale location, or insufficient data. Ops classification can be called by admin and is available in support response. Log tool name and order id, not sensitive payloads. If an LLM is added later, require structured tool calls and only let it phrase the returned facts; the demo works without an external paid AI service.

## OCI Always Free deployment and zero-charge guardrails

Deployment is the only deferred project scope. The local Compose stack and image build are present; no public OCI deployment or deployed-site verification is claimed.

Deploy a single ARM64-compatible Linux VM in the selected OCI India home region (Mumbai or Hyderabad). Compose services: app/API, worker, PostgreSQL, Redis, and a reverse proxy for HTTPS. Bind databases only to the private Compose network; expose only SSH and HTTPS. Use a persistent Docker volume for PostgreSQL. Configure JWT and webhook secrets as OCI environment/secrets, never repository files. Set `EVAL_ACTORS_ENABLED=true` only on the evaluator deployment if required.

Stay on Oracle's Free Tier and create only resources visibly marked **Always Free**; do not upgrade the account, do not create paid trial-credit resources, and do not add paid load balancers, managed databases, or block storage beyond free limits. A card verification hold may occur at signup. VM capacity is not guaranteed. Keep the portable Docker Compose path so a different zero-cost demo path can be used if no free VM is available. Document the live URL and smoke-check HTTPS, `/docs`, webhook, dispatch, and SSE from outside the VM.

## Key trade-offs

- PostgreSQL enforces correctness; Redis speeds nearby queries and short-lived counters.
- One codebase with separate API and worker processes is small enough for three days but survives worker restarts through durable dispatch jobs.
- Sequential offers prioritize simple single-winner correctness; batch is deliberately conservative and atomic.
- ETA is an explicit estimate; support classifies observable delay evidence and never fabricates status.
- OCI Always Free can host this demo at no compute rent if limits are respected, but capacity, signup verification, and free-tier availability are outside the app's control.
