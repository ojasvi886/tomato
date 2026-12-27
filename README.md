# Tomato Live Backend

Backend-only Spring Boot implementation for order lifecycle, payment confirmation, asynchronous rider dispatch, live tracking, and grounded support. See [ARCHITECTURE.md](ARCHITECTURE.md) for the design and API contract, and [PLAN.md](PLAN.md) for implementation status.

## Status

The implementation covers order lifecycle and payment, asynchronous dispatch, rider locations, batching, surge-aware assignment, SSE tracking, grounded support, and rate limits. The live API docs are available at [tomato.services](https://tomato.services/swagger-ui/index.html), and the health endpoint is [https://tomato.services/actuator/health](https://tomato.services/actuator/health).

## Stack and local run

Java 25, Maven, PostgreSQL, Redis, Docker Compose:

1. From `tomato-live/`, copy `.env.example` to `.env` and fill local-only development values. `.env` is ignored by Git.
2. Run `docker compose up -d` from `tomato-live/` to start PostgreSQL, Redis, API, and a separate dispatch worker container.
3. Open `http://localhost:8080/docs` for OpenAPI.

Never commit `.env`, private keys, real JWT secrets, or webhook signing secrets.

## Deployment target

The hackathon demo runs on a Google Cloud Compute Engine Linux VM. Caddy runs on the VM as a reverse proxy, terminates HTTPS for `tomato.services`, and forwards requests to the API on port 8080. Public links should use `https://tomato.services`; the direct VM port is `http://35.207.209.140:8080`. PostgreSQL and Redis are not intended to be publicly exposed. Caddy obtains and renews the TLS certificate automatically. The VM, disk, and network usage may still incur Google Cloud charges; Caddy and the certificate do not add a separate fee. Restrict SSH to trusted source addresses. Compose sets memory limits and `restart: unless-stopped` for API, worker, PostgreSQL, and Redis. The VM uses persistent PostgreSQL storage without scheduled backups.

## Environment variables

`DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `REDIS_HOST`, `REDIS_PORT`, `JWT_SECRET`, `WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `DISPATCH_RADIUS_METERS`, `DISPATCH_GEO_REBUILD_INTERVAL_SECONDS`, `RIDER_LOCATION_PING_SECONDS`, `ETA_AVERAGE_SPEED_KMH`, `SURGE_PRESSURE_THRESHOLD`, `SURGE_WEIGHT`, `RATE_LIMIT_*`, and `OPENROUTER_API_KEY`, `OPENROUTER_MODEL`, `OPENROUTER_BASE_URL`, `OPENROUTER_TIMEOUT`. Rate-limit defaults are 30 order creates, 30 rider locations, 20 support requests, 10 eval requests, and 300 webhooks per minute. Support defaults to OpenRouter's `openrouter/free` router. Keep secrets in the untracked `tomato-live/.env`, never in Git. The deployed evaluator hook uses `EVAL_ACTORS_ENABLED=true` and the brief's signing secret `WEBHOOK_SECRET=whsec_aiopen_r2_test`. The committed `.env.example` uses placeholders and defaults the evaluator hook to disabled. Without an OpenRouter key, or when the provider fails, times out, or returns an invalid tool call, support falls back to deterministic local answers. There is no login route.

## Dispatch simulator

Run `python scripts/simulate_dispatch.py` from `tomato-live/` after starting the stack and setting `WEBHOOK_SECRET` to the API's configured webhook secret. By default it creates 200 orders and 100 riders. Set `SIM_ORDERS`, `SIM_RIDERS`, and `SIM_CONCURRENCY` to change the workload; concurrency defaults to 30. For the hackathon workload, use 300 orders and 100 riders. The script reports setup time separately from dispatch and delivery time, checks assignment/capacity violations, and exits unsuccessfully if orders remain undelivered after five minutes.

The simulator creates actors, orders, payments, and delivery history in the target database and does not delete them. Use a disposable database or clear test data before another benchmark. It retries HTTP 429 responses and transient network failures; use it against a test deployment, not a production system.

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

## Local test tokens

There is no password-based login endpoint. For a disposable local run, enable the eval hook in `.env`, restart Compose, then create actors:

```bash
curl -X POST http://localhost:8080/api/eval/actors \
  -H 'Content-Type: application/json' \
  -d '{"riders":1,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}'
```

Use the returned `customers[0].token`, `restaurants[0].token`, and `riders[0].token` as Bearer tokens for requests of the matching role. Rider objects expose `id`, `token`, and `capacity`; restaurant/customer objects expose `id` and `token`. These credentials are generated for the local database and should not be saved in the repository. Set `EVAL_ACTORS_ENABLED=false` when the hook is not needed.

To get a short-lived admin token for a local walkthrough, run `python scripts/create_local_admin_token.py` from `tomato-live/`. The script signs a one-hour admin JWT using the local `.env` secret and prints it to the terminal; it adds no admin-creation API route. Keep the token private and do not commit it.

## Implemented feature coverage

- Mandatory: JWT roles and validation; state machine/idempotency; Redis GEO and 60-second offline rule; async race-safe dispatch and capacity; SSE and ETA; signed idempotent payment; grounded support responses and delay classification.
- Bonus: batch up to two compatible orders; surge-aware rider scoring; rate limits.
- Verification: concurrent accept/timeout/capacity tests, a configurable 200-order/100-rider simulator, and contract tests for support and SSE. Testcontainers requires Docker to execute the integration suite.

## Test logins and test results

No long-lived test credentials are committed. With `EVAL_ACTORS_ENABLED=true`, create disposable actor tokens using `POST /api/eval/actors`.

Local verification on 2026-12-27: `mvn test` passed all 25 tests (8 dispatch-race tests, 14 application/API tests, and 3 OpenRouter service tests), with no failures, errors, or skips. Coverage includes OpenRouter tool selection/fallback, support ownership, stale rider locations, dispatch races, and SSE behavior. The local Compose stack was stopped after verification; its persistent volumes were left intact.

Live GCE verification: the HTTPS domain `/swagger-ui/index.html` loaded, and `/actuator/health` returned `UP`. The evaluator actor hook returned the required actor shapes. Live checks covered role enforcement, validation, idempotency, forged/replayed payment rejection, asynchronous offer acceptance, expired-offer rejection, SSE snapshots and status/location/ETA events, rider exclusion after 65 seconds without a ping, two-order batch offer and acceptance, a 429 rate-limit response, and grounded support answers. The ETA fix was deployed and checked live: a nearby rider produced the 60-second minimum, and a rider about 900 metres away produced 131 seconds.

After clearing test data from the VM, the updated simulator passed at 300 orders and 100 riders with concurrency 30: 300 assigned, 300 delivered, zero duplicate-assignment or capacity violations, 10.78 seconds to prepare orders, 65.92 seconds for dispatch and delivery, and 90.88 seconds total. A 200/100 run also passed: 200 assigned and delivered, zero violations, 5.42 seconds setup, 60.44 seconds dispatch/delivery, 74.61 seconds total. These timings are measured against the live demo and can vary with deployment load.

## AI usage log and support implementation

AI assistance was used to implement and document tracking, support, rate limiting, and integration tests. The support endpoint checks customer ownership before accessing order facts. When configured, OpenRouter selects one of three read-only tools (`get_order_status`, `get_latest_rider_location`, and `get_delay_evidence`); the backend supplies only facts already loaded for that authorized order, and the model writes a concise answer grounded in those facts. The model cannot query the database or change order state. An 8-second default timeout and deterministic local fallback cover provider failures and invalid calls. No OpenRouter key is required for local operation; provider availability and free-tier limits can change.
