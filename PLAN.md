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

1. [In progress] Add rider location updates, Redis GEO update, PostgreSQL timestamp persistence, 60-second offline detection and offer-list route. Location persistence, GEO, 60-second online filtering, and offer-list route are implemented; five-second ping enforcement remains pending.
2. [In progress] Add durable dispatch job/outbox and independent worker process; worker uses `SKIP LOCKED`, nearby candidates, radius, score, one rider offer at a time, 30-second expiry, next-rider retry, and backoff/no-rider reason. Durable jobs, `SKIP LOCKED`, one-at-a-time offers, expiry, exponential retry, independent Compose worker, configurable radius, and deterministic distance/idle/pressure ranking are implemented. Pressure currently uses the global ready-job to online-free-rider ratio; cell-local pressure remains pending.
3. [In progress] Implement accept as one database transaction with live-offer check, one-order winner constraint, and conditional rider capacity reservation. Core transaction and conditional reservation are implemented; race tests for two acceptors, timeout-vs-accept, two orders for last capacity, and worker retry remain pending.
4. Implement conservative two-order batch (same restaurant, nearby drop-offs, combined capacity, atomic offer/accept) with single-order fallback. Keep each order status/tracking individually visible.
5. Add deterministic surge-aware ranking by local pressure, distance, idle time, and UUID tie-break; expose the chosen reason in logs.
6. Build simulator: seed 100 moving riders, create 200 orders, progress payment/restaurant-ready, and report offers, delivered states, capacity violations and duplicate assignments. Run race suite and simulator locally.
7. Deploy the API and worker processes to OCI, check memory/health, then repeat actor creation, payment, ready-to-offer, accept, expired-offer, capacity, batch and surge scenarios on the public URL.

**Checkpoint/commit:** `feat: add rider locations and race-safe dispatch`; `feat: add batching and surge-aware assignment` after their specific tests pass.

## Day 3 — SSE, support, rate limits, final verification

1. Add SSE snapshot, named `status`/`location`/`eta`/`delay` events, event IDs/reconnect, heartbeat, access checks, and ETA recompute on ping. Verify tracking from an external client against the deployed URL.
2. Add grounded support parser and internal tools for customer-scoped status, location, timeline and delay classification. Exercise both required questions and unknown/unauthorized orders. Record tool usage and grounded-data behavior.
3. Add Redis-backed rate limits for create order, rider location, support, eval/login and webhook, with standard 429 response and `Retry-After`.
4. Run exact contract smoke script against the live deployment: eval actors; create/replay/conflict order; sign webhook with `whsec_aiopen_r2_test`; transition READY; get offers; accept/timeout; read order; consume SSE; ask support; trigger rate limit. Never place the webhook secret in committed files.
5. Run dispatch race tests and simulator again. Fix all mandatory failures before tuning bonuses.
6. Finish README with setup, env table, test logins/eval hook, exact curl examples, tests/results, feature status, deployment URL, known limitations, and honest AI usage log. Finish `ARCHITECTURE.md` with diagram, model, invariants, and trade-offs.
7. Check public repo, inspect files/history for secrets, confirm Docker build and OCI resource labels are Always Free, and open deployed URL in an incognito browser.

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
