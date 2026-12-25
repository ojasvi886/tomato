# Three-Day Implementation Plan

## Definition of done

The project is ready only when all mandatory routes, evaluator hooks, and the three bonus features work on the public HTTPS deployment; race tests and the 200-order/100-rider simulator pass locally; `/docs` and README are useful; and no secrets are committed. A passing local demo alone does not satisfy the brief's live-link rule.

Build in vertical slices. Deploy a tiny image to OCI on Day 1 before spending time on the full app, so signup, free VM capacity, ARM Docker build, firewall, and URL are discovered early. Only create OCI resources marked Always Free. If no free VM can be provisioned, pause deployment choices and agree a zero-cost fallback before creating cloud resources.

## Day 1 — Skeleton, actors, auth, orders, payment

1. Create Java 25 Spring Boot Maven application and modular packages. Add Web, Validation, Security, JPA, PostgreSQL, Redis, Flyway, springdoc, Actuator/health, and test dependencies.
2. Add ARM64-compatible multi-stage Dockerfile, Compose for app/API + worker + Postgres + Redis + Caddy (or equivalent HTTPS proxy), `.env.example`, `.gitignore`, and README. Start an OCI Always Free VM provisioning attempt and deploy a hello/health endpoint immediately.
3. Create Flyway schema, JWT auth/role/ownership checks, shared validation/error response, `/docs`, and exact `POST /api/eval/actors` behind `EVAL_ACTORS_ENABLED`.
4. Implement order creation with `Idempotency-Key`, total in minor units, order read, restaurant transitions and cancellation policy. Verify exact required JSON fields.
5. Implement signed payment webhook against raw body, required secret through environment, timestamp window, event dedupe, and only-on-success transition to `ACCEPTED`.
6. Add integration tests for auth roles, validation/error shape, idempotency same/different payload, legal/illegal state changes, valid/forged/stale/replayed/payment-mismatched webhook.

**Checkpoint/commit:** `chore: bootstrap spring boot service` for skeleton/config/docs; `feat: add auth orders and payment flow` after Day 1 tests pass.

## Day 2 — Locations, dispatch, concurrency, bonus assignment

1. Rider location persistence, Redis GEO candidate filtering, 60-second online filtering plus stale GEO cleanup, offer-list route, and configurable five-second ping throttling are implemented.
2. Durable jobs, `SKIP LOCKED`, one-at-a-time offers, expiry, exponential retry, independent Compose worker, configurable radius, and deterministic distance/idle/local-cell-pressure ranking are implemented. Pressure uses a coarse 0.1-degree cell.
3. Transactional acceptance and capacity reservation are implemented and verified with races for two orders competing for the rider's last capacity slot and offer timeout versus acceptance. Worker no-rider retry is covered.
4. Conservative two-order batching is implemented for same-restaurant ready orders with destinations within 2 km and sufficient rider capacity. Single-order dispatch is used when batch conditions or capacity fail.
5. Surge-aware ranking uses cell pressure, distance, idle time, configurable surge weight, and rider UUID tie-break; dispatch scores and no-rider reasons are logged. Batch route order starts with the drop-off closest to the restaurant.
6. `tomato-live/scripts/simulate_dispatch.py` seeds 100 riders and 200 orders, sends rider keepalive pings during long runs, and reports assignments, deliveries, duplicate assignments, and timeout.
7. Local API and worker Compose stack, race suite, and simulator pass. OCI deployment and public URL verification remain pending because no OCI target is configured in the workspace.

**Checkpoint/commit:** `feat: add rider locations and race-safe dispatch`; `feat: add batching and surge-aware assignment` after their specific tests pass.

## Day 3 — SSE, support, rate limits, final verification

1. Added SSE snapshot, named status/location/ETA/delay events, durable event IDs/reconnect replay, heartbeat, access checks, and configurable ETA speed. OCI URL verification is pending.
2. Added and locally verified grounded support for status/location and delay questions, with customer scoping and tool-use logs.
3. Added and locally verified Redis fixed-window limits for order create, rider location, support, eval/login and webhook, with standard 429 response and `Retry-After`.
4. Local contract smoke checks passed for eval actors, order create, support, SSE, and rate limiting. OCI deployed URL contract checks remain pending; no webhook secret was committed.
5. Dispatch race tests pass. Simulator passed with the Redis GEO candidate implementation: 200 assigned and delivered, zero duplicate/capacity violations, and no timeout. Simulator keeps rider pings current during long runs.
6. Updated README and architecture notes with setup, env settings, feature state, and verification results.
7. Local Docker build passed. OCI deployment and public URL review are intentionally deferred per instruction.

**Checkpoint/commit:** `feat: add live tracking and grounded support`; `feat: add rate limits and final bonus polish`; `docs: publish deployment and verification guide`.

## Evaluation coverage map

| Brief item | Implementation/proof |
| --- | --- |
| M1 auth, roles, validation, consistent errors | JWT + ownership checks + DTO constraints + error envelope tests |
| M2 state machine, idempotency | DB transactions + unique idempotency key + transition tests |
| M3 locations/offline | Redis GEO + latest timestamp + 60-second cutoff tests |
| M4 dispatch races/capacity | durable worker + locked state + concurrency tests + 200/100 simulator |
| M5 live tracking/ETA | SSE events + ETA estimate + deployed stream check |
| M6 payment signature/replay | raw-body HMAC + timestamp tolerance + unique event id tests |
| M7 support and delay reasons | real internal tool calls + source-based answers + classifier evidence |
| G1 dispatch race integration tests | Day 2 concurrency test suite |
| G2 simulator | runnable script for 200 orders and 100 moving riders |
| Bonus batching | atomic batch of up to two compatible orders |
| Bonus surge-aware assignment | deterministic pressure/distance/idle score |
| Bonus rate limiting | Redis limiter returning 429 |

## Scope control

All required and bonus features are in the target. If implementation time slips, keep interfaces/data model for all bonuses, but first finish and deploy M1–M7 and prove dispatch correctness. Do not represent a stub or unverified feature as complete in README. Prefer deterministic, explainable support with no paid AI dependency.

## Commit guidance

Commit each working slice, not every file. User runs Git commands. Suggested sequence above can be adjusted to match actual contents. The event screenshot requests commits across five days; make truthful commits on actual work days and never rewrite timestamps to imply work happened on other days. Keep `.env`, private keys, webhook signing material, and generated evaluator tokens out of the repo and history.
