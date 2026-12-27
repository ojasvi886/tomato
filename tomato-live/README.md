# Tomato Live service

This directory contains the Spring Boot application, Docker Compose configuration, and utility scripts.

- Project overview, setup, API contract, and live verification: [../README.md](../README.md)
- Architecture and design notes: [../ARCHITECTURE.md](../ARCHITECTURE.md)
- Implementation status and evaluation coverage: [../PLAN.md](../PLAN.md)
- Dispatch load simulator: [`scripts/simulate_dispatch.py`](scripts/simulate_dispatch.py)

Start the local PostgreSQL, Redis, API, and dispatch worker with `docker compose up -d` from this directory. Keep `.env` local; it is ignored by Git.
