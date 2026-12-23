# Tomato Live Backend

Backend-only Spring Boot implementation for order lifecycle, payment confirmation, asynchronous rider dispatch, live tracking, and grounded support. See [ARCHITECTURE.md](ARCHITECTURE.md) for design and [PLAN.md](PLAN.md) for the three-day build and verification plan.

## Status

Day 1 implementation is in place and has passed local HTTP smoke checks against PostgreSQL and Redis containers. Day 2 includes authenticated rider location updates with five-second throttling, persisted coordinates/timestamps, Redis GEO indexing, durable dispatch jobs on READY, expiring offers, exponential retry after expiry/no eligible riders, radius filtering, deterministic distance/idle/local-cell-pressure ranking, transactional capacity reservation, and conservative two-order batches when destinations are within 2 km. The capacity race test and 200-order/100-rider simulator pass locally. The simulator requires the local API/worker and `WEBHOOK_SECRET`; run `python tomato-live/scripts/simulate_dispatch.py` from the repository root. OCI deployment remains unverified because no OCI target is configured.

## Planned stack and local run

Java 25, Maven, PostgreSQL, Redis, Docker Compose. Once implementation files are added:

1. Copy `.env.example` to `.env` and fill local-only development values. `.env` is ignored by Git.
2. Run `docker compose up -d` from `tomato-live/` to start PostgreSQL, Redis, API, and a separate dispatch worker container.
3. Open `http://localhost:8080/docs` for OpenAPI.

Never commit `.env`, private keys, real JWT secrets, or webhook signing secrets.

## Deployment target

OCI Always Free VM in India (Mumbai or Hyderabad home region), if free capacity is available. Run API and separate dispatch worker plus PostgreSQL/Redis on the VM. Provision only resources marked **Always Free** and do not upgrade to paid. A temporary payment-card verification hold may occur during Oracle signup. Deployment setup and public URL will be added after smoke checks.

## Environment variables (planned)

`DATABASE_URL`, `REDIS_URL`, `JWT_SECRET`, `WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `DISPATCH_RADIUS_METERS`, `OFFER_TIMEOUT_SECONDS`, `ETA_AVERAGE_SPEED_KMH`, `SURGE_*`, and `RATE_LIMIT_*`. Exact values and defaults will be documented in `.env.example` an td thisable when the application is implemented. Put the evaluator-provided webhook secret in deployment environment configuration only; never commit its value.

## Required API

`POST /api/orders`, `POST /api/orders/{id}/status`, `POST /api/riders/{id}/location`, `POST /api/riders/{id}/offers/{offerId}/accept`, `GET /api/riders/{id}/offers`, `GET /api/orders/{id}`, `GET /api/orders/{id}/track` (SSE), `POST /api/payments/webhook`, `POST /api/support/ask`, and gated `POST /api/eval/actors`. Keep the required paths and test JSON keys exact. API docs will be at `/docs`.

## Planned feature coverage

- Mandatory: JWT roles and validation; state machine/idempotency; Redis GEO and 60-second offline rule; async race-safe dispatch and capacity; SSE and ETA; signed idempotent payment; tool-grounded support and delay classification.
- Bonus: batch up to two compatible orders; surge-aware rider scoring; rate limits.
- Simulator/tests: concurrent accept/timeout/capacity cases and a 200-order/100-moving-rider simulation.

## Test logins and test results

No long-lived test credentials are committed. With `EVAL_ACTORS_ENABLED=true`, create disposable actor tokens using `POST /api/eval/actors`.

Local smoke checks passed: evaluator actor creation; order creation, idempotent replay and key-reuse conflict; valid payment webhook; transition to READY; order lookup; `/docs` (HTTP 200); forged payment rejected; payment replay rejected; unpaid order transition rejected. `mvn test` passes all 7 tests, including capacity contention, timeout-vs-accept, and no-rider retry coverage. The 200-order/100-rider simulator passes against the local Compose API and worker: 200 assigned and delivered, zero duplicate/capacity violations, no timeout.

## AI usage log

To be updated honestly during development with AI tools used, what they helped create, and any code the developer reviewed or changed. Support answers will be grounded in order data through application tool calls; no paid external model is required.
