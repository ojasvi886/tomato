# Tomato Live Backend

Backend-only Spring Boot implementation for order lifecycle, payment confirmation, asynchronous rider dispatch, live tracking, and grounded support. See [ARCHITECTURE.md](ARCHITECTURE.md) for design and [PLAN.md](PLAN.md) for the three-day build and verification plan.

## Status

Day 1–3 implementation includes durable SSE tracking snapshots/events/reconnect, configurable ETA updates, customer-scoped grounded support, Redis fixed-window limits, outbox consumption, and Redis GEO rebuilds. Orders can optionally include item lines whose sum matches the total; accepted two-order assignments are recorded as delivery batches. Local integration suite passes. OCI deployment remains intentionally unverified.

## Stack and local run

Java 25, Maven, PostgreSQL, Redis, Docker Compose:

1. Copy `.env.example` to `.env` and fill local-only development values. `.env` is ignored by Git.
2. Run `docker compose up -d` from `tomato-live/` to start PostgreSQL, Redis, API, and a separate dispatch worker container.
3. Open `http://localhost:8080/docs` for OpenAPI.

Never commit `.env`, private keys, real JWT secrets, or webhook signing secrets.

## Deployment target

OCI Always Free VM in India (Mumbai or Hyderabad home region), if free capacity is available. Run API and separate dispatch worker plus PostgreSQL/Redis on the VM. Provision only resources marked **Always Free** and do not upgrade to paid. A temporary payment-card verification hold may occur during Oracle signup. Deployment setup and public URL will be added after smoke checks.

## Environment variables

`DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `REDIS_HOST`, `REDIS_PORT`, `JWT_SECRET`, `WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `DISPATCH_RADIUS_METERS`, `RIDER_LOCATION_PING_SECONDS`, `ETA_AVERAGE_SPEED_KMH`, `SURGE_PRESSURE_THRESHOLD`, `SURGE_WEIGHT`, and `RATE_LIMIT_*`. Rate-limit defaults are 30 order creates, 30 rider locations, 20 support requests, 10 eval requests, and 300 webhooks per minute. There is no login route. Put the evaluator-provided webhook secret in deployment environment configuration only; never commit its value.

## Required API

`POST /api/orders`, `POST /api/orders/{id}/status`, `POST /api/riders/{id}/location`, `POST /api/riders/{id}/offers/{offerId}/accept`, `GET /api/riders/{id}/offers`, `GET /api/orders/{id}`, `GET /api/orders/{id}/track` (SSE), `POST /api/payments/webhook`, `POST /api/support/ask`, and gated `POST /api/eval/actors`. Keep the required paths and test JSON keys exact. API docs will be at `/docs`.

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

## Planned feature coverage

- Mandatory: JWT roles and validation; state machine/idempotency; Redis GEO and 60-second offline rule; async race-safe dispatch and capacity; SSE and ETA; signed idempotent payment; tool-grounded support and delay classification.
- Bonus: batch up to two compatible orders; surge-aware rider scoring; rate limits.
- Simulator/tests: concurrent accept/timeout/capacity cases, a 200-order/100-moving-rider simulation, and Day 3 contract tests for support and SSE. Testcontainers requires Docker to execute the integration suite.

## Test logins and test results

No long-lived test credentials are committed. With `EVAL_ACTORS_ENABLED=true`, create disposable actor tokens using `POST /api/eval/actors`.

Verification on 2026-12-25: `mvn test` passes all 18 tests, including dispatch races, outbox/GEO recovery, delivery batch completion/capacity release, item total validation, cancellation/idempotent transitions, stale/mismatched payment webhooks, support ownership/freshness, SSE snapshot/replay/heartbeat, and automated 429 coverage. Local Compose build and startup pass. Smoke checks returned `/docs` 302 to Swagger UI, health `UP`, and support delay category `PAYMENT_PENDING`. The simulator passed against Redis GEO: 200 orders assigned and delivered, zero duplicate/capacity violations, no timeout. It refreshes rider locations during long runs to honor the 60-second online cutoff. OCI deployment and public URL verification are intentionally deferred.

## AI usage log

AI assistance was used to implement and document Day 3 tracking, support, rate limiting, and integration tests. Support answers are grounded in PostgreSQL order and event data; no paid external model is used.
