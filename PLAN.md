# Implementation Plan and Status

## Project status

The local backend implementation is complete against the current project scope. It includes order and payment flows, dispatch, rider locations, tracking, support, and the three planned bonus features. Google Cloud Compute Engine provisioning, deployment, and checks against a public URL are deferred.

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

Implemented in commits `c3ed8bc`, `7b85099`, and `6e98811`. OpenRouter's `openrouter/free` router is the default and selects a free model compatible with the declared read-only tools. The integration makes one selection request and one grounded response request, with an 8-second timeout per request, and falls back to deterministic local support when the key is absent or the provider response fails validation. Customer/order authorization runs before support facts are read or sent. Compose forwards OpenRouter settings to the API and worker. The full local suite passed 25 tests. A live request first got a provider-pool 429 using a single-provider Gemma free model; after switching to `openrouter/free`, a live request successfully selected `get_order_status` and returned a grounded answer. OpenRouter model availability and limits can change; verify them before a judge demo.

## Local verification record

Historical verification on 2026-12-25: `mvn test` passed 22 tests (8 dispatch-race tests and 14 application/API tests). The latest local verification passed 25 tests, adding 3 mocked OpenRouter tests for all tool choices, grounded tool result handoff, invalid output, provider failure, and missing key fallback. Docker/Testcontainers is required for the full suite. The Compose stack reported health `UP`, and a live OpenRouter free-router support request successfully used `get_order_status`. The timed 300-order/100-rider simulator passed in 44.67 seconds: all orders were assigned and delivered, with zero duplicate-assignment/capacity violations and no timeout. Full Redis GEO recovery rebuilds run once per minute by default; normal rider pings still update GEO immediately. A local one-hour admin JWT helper was verified to issue a token with the `ADMIN` role. OCI deployment and public URL verification remain deferred.

## Deferred work

Only GCE and public-site work is deferred by this plan:

- Provision a Google Cloud Compute Engine VM and review its ongoing costs.
- Configure the GCP firewall for public TCP 8080, persistent PostgreSQL storage, and environment secrets.
- Deploy the API and separate worker.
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
| M7 grounded support | Customer-scoped authorization, OpenRouter read-only tools, grounded answers, delay evidence, deterministic fallback, and mocked/live verification |
| Bonus: batching | Atomic two-order offer and capacity reservation |
| Bonus: surge-aware assignment | Cell pressure, distance/idle score, deterministic tie-break |
| Bonus: rate limiting | Redis fixed-window counters and standard 429 response |
