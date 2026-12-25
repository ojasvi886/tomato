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
- Customer-scoped deterministic support answers based on order and event data, with delay classifications. It uses named database helper calls, not an LLM; model-driven AI tool selection remains unimplemented.
- Redis fixed-window limits for order creation, rider location, support, evaluator actor creation, and payment webhooks.
- OpenAPI route descriptions and authentication documentation at `/docs`.
- Local-only short-lived admin JWT helper for walkthroughs; it uses the configured local JWT secret and exposes no admin-creation API.

## Completed local task — OpenRouter support tool selection

The current support endpoint uses deterministic intent parsing. The next local implementation task is to add model-driven tool selection through OpenRouter, keeping the integration small and the existing deterministic behavior as a fallback.

### Scope

- Read `OPENROUTER_API_KEY` and a pinned, tool-capable model ID from environment configuration. Keep the API key out of source control; use a placeholder in `.env.example`.
- Call OpenRouter's OpenAI-compatible chat completions API from a dedicated Java service, with a short timeout and one tool-selection/response cycle.
- Expose only three read-only support tools to the model: `get_order_status`, `get_latest_rider_location`, and `get_delay_evidence`.
- Enforce customer/order authorization in the backend before tool execution. The model must not access the database directly or change order state.
- Give tool results back to the model for a concise answer grounded in those returned facts.
- Fall back to the existing deterministic support behavior when the provider is unavailable, times out, or returns an invalid tool call. Do not invent a status or location.

### Local verification and documentation

- Test model selection for status/location/delay questions, invalid tool output, provider failure fallback, authorization, and grounded responses.
- Run the existing test suite and manually try representative support requests with a local OpenRouter key.
- Document setup, configuration, fallback behavior, and AI usage in `README.md` and `.env.example`.
- Before a judge demo, confirm the pinned model still supports tool calls and check the provider's current free-tier limits.

Implemented in commit `c3ed8bc`, with model/test follow-up in `7b85099`. The optional OpenRouter integration uses a pinned default model, a single declared read-only tool selection, and a grounded response call. It is bounded by an 8-second configurable timeout and falls back to deterministic local support when the key is absent or the provider response fails validation. Customer/order authorization runs before support facts are read or sent. Compose forwards the OpenRouter environment settings to the API and worker. The full local suite passed 25 tests. A live request with a configured key received OpenRouter HTTP 429 (`TooManyRequests`), and fallback worked; a successful provider generation remains unverified until the account/model free quota permits it. OpenRouter model availability and limits can change; verify tool support and account limits before a judge demo.

## Local verification record

On 2026-12-25, `mvn test` passed all 22 tests (8 dispatch-race tests and 14 application/API tests). Coverage includes HTTP ownership and transition checks, payment replay idempotency, dispatch races and retries, batch timing/capacity, and deterministic surge tie-breaking. The suite required Docker/Testcontainers. After fixing a UUID parameter cast in the dispatch candidate query, the Compose stack was rebuilt and the timed 300-order/100-rider simulator passed in 44.67 seconds: all orders were assigned and delivered, with zero duplicate-assignment/capacity violations and no timeout. Full Redis GEO recovery rebuilds run once per minute by default; normal rider pings still update GEO immediately. A local one-hour admin JWT helper was verified to issue a token with the `ADMIN` role. OCI deployment and public URL verification remain deferred.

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
