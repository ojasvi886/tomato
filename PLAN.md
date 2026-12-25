# Implementation Plan and Status

## Current status

All application and local verification work is implemented. The only deferred scope is OCI provisioning, deployment, and testing against a public HTTPS URL. The implementation and local evidence are summarized in [README.md](README.md); detailed design is in [ARCHITECTURE.md](ARCHITECTURE.md).

## Completed checkpoints

### Day 1 — Actors, auth, orders, and payment

- Spring Boot 4 / Java 25 Maven service with PostgreSQL, Redis, Flyway, Spring Security, validation, Actuator, and springdoc.
- JWT actor tokens and role/ownership enforcement. `POST /api/eval/actors` is controlled by `EVAL_ACTORS_ENABLED`.
- Order creation with idempotency, optional item lines, minor-unit totals, participant reads, and guarded status transitions.
- Raw-body HMAC payment webhook with timestamp validation, event deduplication, and payment-state transition.
- Shared validation and API error response format.

### Day 2 — Locations and dispatch

- Rider location ingestion, Redis GEO candidate index, five-second ping throttling, and 60-second online cutoff.
- Durable dispatch jobs/outbox handling, independent worker process, sequential expiring offers, retries, capacity reservation, and race-safe acceptance.
- Conservative same-restaurant two-order batches and deterministic surge-aware candidate scoring.
- Dispatch race coverage and `tomato-live/scripts/simulate_dispatch.py` for 200 orders and 100 riders.

### Day 3 — Tracking, support, and rate limits

- SSE snapshot, persisted event IDs, reconnect replay, status/location/ETA/delay events, and heartbeats. Stream pollers stop on completion, timeout, and error.
- Customer-scoped grounded support responses and delay classifications.
- Redis fixed-window limits for order creation, rider location, support, evaluator actor creation, and payment webhooks.
- OpenAPI route descriptions and auth documentation at `/docs`.

## Local verification already recorded

The README records the existing local verification: 18 Maven tests, local Compose build/startup, API smoke checks, and a simulator run with 200 assigned and delivered orders and no duplicate/capacity violations or timeout. These results are historical project evidence; rerun the checks after later code changes before relying on them as current.

## Remaining work: OCI only

- Provision an eligible Always Free VM if capacity is available.
- Configure HTTPS reverse proxy, host firewall, persistent PostgreSQL storage, and environment secrets.
- Verify the ARM64 image on the target and deploy API plus independent worker.
- Check the public HTTPS URL, `/docs`, webhook flow, dispatch, and SSE from outside the VM.

Do not create paid OCI resources or commit `.env`, signing secrets, private keys, or evaluator tokens.

## Evaluation coverage map

| Brief item | Local implementation/evidence |
| --- | --- |
| M1 auth, roles, validation, errors | JWT, role and ownership checks, DTO constraints, error envelope |
| M2 lifecycle and idempotency | Transactional state transitions and idempotency records |
| M3 locations and offline riders | Redis GEO, persisted latest location, 60-second cutoff |
| M4 dispatch and capacity races | Durable worker, row locks, concurrency tests, 200/100 simulator |
| M5 tracking and ETA | Persisted SSE events, reconnect replay, ETA estimate |
| M6 payment integrity | Raw-body HMAC, timestamp tolerance, event dedupe |
| M7 grounded support | Customer-scoped order/event facts and delay classification |
| Bonus: batching | Atomic two-order offer and capacity reservation |
| Bonus: surge-aware assignment | Cell pressure, distance/idle score, deterministic tie-break |
| Bonus: rate limiting | Redis fixed-window counters and standard 429 response |

## Commit guidance

Keep commits tied to real working slices and actual work dates. Do not rewrite timestamps to imply work happened on other days. This task requested a commit at each remaining-work checkpoint.
