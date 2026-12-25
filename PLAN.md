# Implementation Plan and Status

## Project status

The local backend implementation is complete against the current project scope. It includes order and payment flows, dispatch, rider locations, tracking, support, and the three planned bonus features. OCI provisioning, deployment, and checks against a public URL are deferred.

The implementation is in [`tomato-live/`](tomato-live/). Run instructions and the verification record are in [`README.md`](README.md); design and API contracts are in [`ARCHITECTURE.md`](ARCHITECTURE.md).

## Completed work

### Day 1 — Actors, authentication, orders, and payments

- Spring Boot 4 / Java 25 Maven service using PostgreSQL, Redis, Flyway, Spring Security, validation, Actuator, and springdoc.
- JWT actor tokens, role and ownership checks, and a gated `POST /api/eval/actors` fixture endpoint.
- Order creation with idempotency, optional item lines, integer minor-unit totals, participant reads, and guarded status transitions.
- Payment webhook with raw-body HMAC verification, timestamp validation, event deduplication, and payment-state transition.
- Shared request validation and API error response format.

### Day 2 — Rider locations and dispatch

- Rider location ingestion, Redis GEO candidate index, five-second ping throttling, and a 60-second online cutoff.
- Durable outbox and dispatch jobs, an independent worker process, sequential expiring offers, retries, capacity reservation, and race-safe acceptance.
- Conservative same-restaurant batches of up to two orders created within ten minutes of each other, and deterministic surge-aware candidate scoring.
- Dispatch race tests and `tomato-live/scripts/simulate_dispatch.py` for a 200-order / 100-rider simulation.

### Day 3 — Tracking, support, and rate limits

- SSE snapshots, persisted event IDs, reconnect replay, status/location/ETA/delay events, and heartbeats.
- Customer-scoped support answers based on order and event data, with delay classifications.
- Redis fixed-window limits for order creation, rider location, support, evaluator actor creation, and payment webhooks.
- OpenAPI route descriptions and authentication documentation at `/docs`.

## Local verification record

The README records the latest local verification. Maven tests cover HTTP ownership and transition checks, payment replay idempotency, dispatch races and retries, batch timing/capacity, and deterministic surge tie-breaking. Earlier Compose, API smoke, and simulator results are also recorded there. Rerun local checks after subsequent code changes before relying on older results as current.

## Deferred work

Only OCI and public-site work is deferred by this plan:

- Provision an eligible Always Free VM, subject to capacity.
- Configure HTTPS, firewall rules, persistent PostgreSQL storage, and environment secrets.
- Deploy the ARM64-compatible API and separate worker.
- Check the public URL, `/docs`, webhook flow, dispatch, and SSE from outside the VM.

Do not create paid OCI resources or commit `.env` files, signing secrets, private keys, or evaluator tokens.

## Evaluation coverage map

| Brief item | Local implementation / evidence |
| --- | --- |
| M1 auth, roles, validation, errors | JWT, role and ownership checks, DTO constraints, error envelope |
| M2 lifecycle and idempotency | Transactional state transitions and idempotency records |
| M3 locations and offline riders | Redis GEO, persisted latest location, 60-second cutoff |
| M4 dispatch and capacity races | Durable worker, row locks, race tests, 200/100 simulator |
| M5 tracking and ETA | Persisted SSE events, reconnect replay, ETA estimate |
| M6 payment integrity | Raw-body HMAC, timestamp tolerance, event deduplication |
| M7 grounded support | Customer-scoped order/event facts and delay classification |
| Bonus: batching | Atomic two-order offer and capacity reservation |
| Bonus: surge-aware assignment | Cell pressure, distance/idle score, deterministic tie-break |
| Bonus: rate limiting | Redis fixed-window counters and standard 429 response |
