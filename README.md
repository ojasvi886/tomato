# Tomato Live Backend

Backend-only Spring Boot implementation for order lifecycle, payment confirmation, asynchronous rider dispatch, live tracking, and grounded support. See [ARCHITECTURE.md](ARCHITECTURE.md) for design and [PLAN.md](PLAN.md) for the three-day build and verification plan.

## Status

Architecture and implementation plan finalized. Feature status, public URL, test results, and any remaining gaps must be updated here during implementation. A feature is marked complete only after it works on the live deployment.

## Planned stack and local run

Java 25, Maven, PostgreSQL, Redis, Docker Compose. Once implementation files are added:

1. Copy `.env.example` to `.env` and fill local-only development values.
2. Start the Compose stack.
3. Open `/docs` for OpenAPI. Health endpoint and test commands will be documented after the skeleton exists.

Never commit `.env`, private keys, real JWT secrets, or webhook signing secrets.

## Deployment target

OCI Always Free VM in India (Mumbai or Hyderabad home region), if free capacity is available. Run API and separate dispatch worker plus PostgreSQL/Redis on the VM. Provision only resources marked **Always Free** and do not upgrade to paid. A temporary payment-card verification hold may occur during Oracle signup. Deployment setup and public URL will be added after smoke checks.

## Environment variables (planned)

`DATABASE_URL`, `REDIS_URL`, `JWT_SECRET`, `WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `DISPATCH_RADIUS_METERS`, `OFFER_TIMEOUT_SECONDS`, `ETA_AVERAGE_SPEED_KMH`, `SURGE_*`, and `RATE_LIMIT_*`. Exact values and defaults will be documented in `.env.example` and this table when the application is implemented. Put the evaluator-provided webhook secret in deployment environment configuration only; never commit its value.

## Required API

`POST /api/orders`, `POST /api/orders/{id}/status`, `POST /api/riders/{id}/location`, `POST /api/riders/{id}/offers/{offerId}/accept`, `GET /api/riders/{id}/offers`, `GET /api/orders/{id}`, `GET /api/orders/{id}/track` (SSE), `POST /api/payments/webhook`, `POST /api/support/ask`, and gated `POST /api/eval/actors`. Keep the required paths and test JSON keys exact. API docs will be at `/docs`.

## Planned feature coverage

- Mandatory: JWT roles and validation; state machine/idempotency; Redis GEO and 60-second offline rule; async race-safe dispatch and capacity; SSE and ETA; signed idempotent payment; tool-grounded support and delay classification.
- Bonus: batch up to two compatible orders; surge-aware rider scoring; rate limits.
- Simulator/tests: concurrent accept/timeout/capacity cases and a 200-order/100-moving-rider simulation.

## Test logins and test results

To be filled with disposable evaluator actor tokens and actual test commands/results after implementation. Do not publish long-lived credentials.

## AI usage log

To be updated honestly during development with AI tools used, what they helped create, and any code the developer reviewed or changed. Support answers will be grounded in order data through application tool calls; no paid external model is required.
