# Tomato Live Backend

Backend-only Spring Boot implementation for order lifecycle, payment confirmation, asynchronous rider dispatch, live tracking, and grounded support. See [ARCHITECTURE.md](ARCHITECTURE.md) for the design and API contract, and [PLAN.md](PLAN.md) for implementation status.

## Status

The local implementation covers order lifecycle and payment, asynchronous dispatch, rider locations, batching, surge-aware assignment, SSE tracking, grounded support, and rate limits. OpenAPI documentation is available at `/docs`. OCI provisioning, deployment, and public-site verification are deferred.

## Stack and local run

Java 25, Maven, PostgreSQL, Redis, Docker Compose:

1. Copy `.env.example` to `.env` and fill local-only development values. `.env` is ignored by Git.
2. Run `docker compose up -d` from `tomato-live/` to start PostgreSQL, Redis, API, and a separate dispatch worker container.
3. Open `http://localhost:8080/docs` for OpenAPI.

Never commit `.env`, private keys, real JWT secrets, or webhook signing secrets.

## Deployment target

Target: OCI Always Free VM in India (Mumbai or Hyderabad home region), if free capacity is available. Remaining deployment work is to provision the VM, configure an HTTPS reverse proxy and firewall, run API and separate dispatch worker plus PostgreSQL/Redis, and verify the public URL. Provision only resources marked **Always Free** and do not upgrade to paid. A temporary payment-card verification hold may occur during Oracle signup. No public URL is configured or claimed yet.

## Environment variables

`DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `REDIS_HOST`, `REDIS_PORT`, `JWT_SECRET`, `WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `DISPATCH_RADIUS_METERS`, `RIDER_LOCATION_PING_SECONDS`, `ETA_AVERAGE_SPEED_KMH`, `SURGE_PRESSURE_THRESHOLD`, `SURGE_WEIGHT`, and `RATE_LIMIT_*`. Rate-limit defaults are 30 order creates, 30 rider locations, 20 support requests, 10 eval requests, and 300 webhooks per minute. There is no login route. Put the evaluator-provided webhook secret in deployment environment configuration only; never commit its value.

## Required API

`POST /api/orders`, `POST /api/orders/{id}/status`, `POST /api/riders/{id}/location`, `POST /api/riders/{id}/offers/{offerId}/accept`, `GET /api/riders/{id}/offers`, `GET /api/orders/{id}`, `GET /api/orders/{id}/track` (SSE), `POST /api/payments/webhook`, `POST /api/support/ask`, and gated `POST /api/eval/actors`. Keep the required paths and test JSON keys exact. API docs are available at `/docs` and include route descriptions, bearer-auth requirements, request and response schemas, the standard error format, and SSE behavior.

## Local request examples

```bash
curl -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  -H "Idempotency-Key: demo-order-1" -H "Content-Type: application/json" \
  -d '{"restaurant_id":"RESTAURANT_UUID","total":1250,"delivery_lat":12.97,"delivery_lng":77.59}' \
  http://localhost:8080/api/orders

curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  http://localhost:8080/api/orders/ORDER_UUID/track

curl -H "Authorization: Bearer $CUSTOMER_TOKEN" -H "Content-Type: application/json" \
  -d '{"order_id":"ORDER_UUID","question":"Where is my order?"}' \
  http://localhost:8080/api/support/ask
```

The stream starts with a `snapshot`, then named `status`, `location`, `eta`, and `delay` events. Persisted events have IDs; reconnect with `Last-Event-ID` to replay later events. Heartbeats are SSE comments every 15 seconds.

## Implemented feature coverage

- Mandatory: JWT roles and validation; state machine/idempotency; Redis GEO and 60-second offline rule; async race-safe dispatch and capacity; SSE and ETA; signed idempotent payment; tool-grounded support and delay classification.
- Bonus: batch up to two compatible orders; surge-aware rider scoring; rate limits.
- Verification: concurrent accept/timeout/capacity tests, a 200-order/100-rider simulation, and contract tests for support and SSE. Testcontainers requires Docker to execute the integration suite.

## Test logins and test results

No long-lived test credentials are committed. With `EVAL_ACTORS_ENABLED=true`, create disposable actor tokens using `POST /api/eval/actors`.

Local verification on 2026-12-25: `mvn test` passed 20 tests with no failures or errors. Coverage includes dispatch races, outbox/GEO recovery, batch completion and capacity release, deterministic UUID tie-breaking for equal surge scores, item total validation, customer/restaurant ownership and invalid transitions, cancellation and idempotent transitions, duplicate payment-event replay without duplicate records, support ownership and location freshness, SSE snapshot/replay/heartbeat, and 429 responses. Earlier local Compose build/startup and API smoke checks passed: `/docs` returned 302 to Swagger UI, health was `UP`, and support returned delay category `PAYMENT_PENDING`. The simulator reported 200 orders assigned and delivered with no duplicate assignment, capacity violation, or timeout; it refreshes rider locations during long runs to honor the 60-second online cutoff. Rerun local checks after subsequent changes. OCI deployment and public URL verification remain deferred.

## AI usage log

AI assistance was used to implement and document Day 3 tracking, support, rate limiting, and integration tests. Support answers are grounded in PostgreSQL order and event data; no paid external model is used.
