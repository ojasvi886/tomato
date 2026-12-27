# Implementation Plan and Status

## Project status

The backend implementation and GCE demo deployment are complete against the current project scope. It includes order and payment flows, dispatch, rider locations, tracking, support, and the three planned bonus features. The live API docs are at [https://tomato.services/swagger-ui/index.html](https://tomato.services/swagger-ui/index.html); the health endpoint is [https://tomato.services/actuator/health](https://tomato.services/actuator/health).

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
- Dispatch race tests and a configurable `tomato-live/scripts/simulate_dispatch.py` benchmark (defaults: 200 orders and 100 riders).

### Day 3 — Tracking, support, and rate limits

- SSE snapshots, persisted event IDs, reconnect replay, status/location/ETA/delay events, and heartbeats.
- Customer-scoped support using OpenRouter tool selection over three read-only tools, grounded responses, deterministic fallback, and delay classifications from order/event data.
- Redis fixed-window limits for order creation, rider location, support, evaluator actor creation, and payment webhooks.
- OpenAPI route descriptions and authentication documentation at `/docs`.
- Local-only short-lived admin JWT helper for walkthroughs; it uses the configured local JWT secret and exposes no admin-creation API.

## Completed local task — OpenRouter support tool selection

The support endpoint combines OpenRouter tool selection with deterministic intent-based facts and fallback.

### Scope

- Read `OPENROUTER_API_KEY` and a configurable model/router ID from environment configuration. The default is `openrouter/free`, which selects an available free model with tool support. Keep the API key out of source control; use a placeholder in `.env.example`.
- Call OpenRouter's OpenAI-compatible chat completions API from a dedicated Java service, with a short timeout and one tool-selection/response cycle.
- Expose only three read-only support tools to the model: `get_order_status`, `get_latest_rider_location`, and `get_delay_evidence`.
- Enforce customer/order authorization in the backend before tool execution. The model must not access the database directly or change order state.
- Give tool results back to the model for a concise answer grounded in those returned facts.
- Fall back to the existing deterministic support behavior when the provider is unavailable, times out, or returns an invalid tool call. Do not invent a status or location.

### Local verification and documentation

- Test model selection for status/location/delay questions, invalid tool output, provider failure fallback, authorization, and grounded responses.
- Run the existing test suite and manually try representative support requests with a local OpenRouter key.
- Document setup, configuration, fallback behavior, and AI usage in `README.md` and `.env.example`.
- Before a judge demo, confirm the free router has eligible tool-capable endpoints and check the provider's current free-tier limits.

OpenRouter's `openrouter/free` router is the default and selects a free model compatible with the declared read-only tools. The integration makes one selection request and one grounded response request, with an 8-second timeout per request, and falls back to deterministic local support when the key is absent or the provider response fails validation. Customer/order authorization runs before support facts are read or sent. Compose forwards OpenRouter settings to the API and worker. The mocked test suite covers tool selection, grounded results, invalid output, provider failure, and missing-key fallback. A prior live request successfully selected `get_order_status` and returned a grounded answer. OpenRouter model availability and limits can change; verify them before a judge demo.

## Verification record

Local verification on 2026-12-27: `mvn test` passed 25 tests (8 dispatch-race, 14 application/API, 3 OpenRouter), with no failures, errors, or skips. Docker is required for the full suite.

Live GCE verification: the HTTPS API docs loaded at `tomato.services`, `/actuator/health` returned `UP`, and the evaluator actor hook returned the expected response shape. Signed payment-to-delivery flow passed. Live checks covered role enforcement, validation, idempotency, payment signature and replay handling, asynchronous dispatch, expired-offer rejection, SSE status/location/ETA events, rider exclusion after 65 seconds without a ping, batch offer and acceptance, a 429 rate-limit response, and grounded support answers. ETA was checked at the 60-second minimum and above it (131 seconds for a nearby test route).

After clearing test data from the VM, the updated 300-order/100-rider simulation passed with concurrency 30: all orders assigned and delivered, zero duplicate-assignment or capacity violations, 10.78 seconds of preparation, 65.92 seconds of dispatch/delivery, and 90.88 seconds total. The 200-order/100-rider run also passed in 74.61 seconds total with zero violations. Results vary with deployment load. The simulator leaves its generated test data in the target database; use a disposable database or clear it before another benchmark.

## Deployment notes

The GCE demo uses Caddy for HTTPS at `tomato.services`, proxying to the API on VM port 8080. The API is also reachable directly at `http://35.207.209.140:8080`; use the HTTPS domain for the public demo. Keep PostgreSQL and Redis ports private. Caddy and its TLS certificate have no separate fee, but Google Cloud VM, disk, and network usage may incur charges. The VM has a budget alert; alerts do not cap spending. After judging, disable the evaluator actor hook and stop or delete the VM if it is no longer needed.

Do not commit `.env` files, signing secrets, private keys, or evaluator tokens.

## Evaluation coverage map

| Brief item | Local implementation / evidence |
| --- | --- |
| M1 auth, roles, validation, errors | JWT, role and ownership checks, DTO constraints, error envelope |
| M2 lifecycle and idempotency | Transactional state transitions and idempotency records |
| M3 locations and offline riders | Redis GEO, persisted latest location, 60-second cutoff |
| M4 dispatch and capacity races | Durable worker, row locks, race tests, live 300/100 simulator pass |
| M5 tracking and ETA | Persisted SSE events, reconnect replay, ETA estimate |
| M6 payment integrity | Raw-body HMAC, timestamp tolerance, event deduplication |
| M7 grounded support | Customer-scoped authorization, OpenRouter read-only tools, grounded answers, delay evidence, deterministic fallback, and mocked/live verification |
| Bonus: batching | Atomic two-order offer and capacity reservation |
| Bonus: surge-aware assignment | Cell pressure, distance/idle score, deterministic tie-break |
| Bonus: rate limiting | Redis fixed-window counters and standard 429 response |
