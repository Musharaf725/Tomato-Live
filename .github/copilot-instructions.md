# Tomato Live: rules for Copilot

`docs/brief.md` is the source of truth. `docs/DESIGN.md` records our decisions.

## Stack
Java 17, latest stable Spring Boot 4.x, Maven wrapper, PostgreSQL, Flyway, JWT.
No Docker on the developer machine and no Testcontainers.

## Structure
Package by module under `com.tomatolive`. Inside a module use `api` (controllers, DTOs),
`service`, `domain` (entities, enums) and `repo`, only where needed.

## Code rules
- Controllers stay thin. Business logic lives in services.
- DTOs at the API boundary, never entities.
- One error format: {"error":{"code","message","details"}}.
- Schema changes only through Flyway migrations. Never ddl-auto create or update.
- Keep API paths and JSON field names exactly as in the brief.
- Secrets come from environment variables. Never commit or log them.

## Correctness rules
- Dispatch never runs inside an HTTP request.
- Concurrency safety comes from the database (conditional updates, unique indexes), not Java locks.
- No in-memory state on which persisted business correctness depends. Ephemeral SSE subscriber
  state is permitted for the documented single-instance tracking design; multi-instance
  tracking requires a shared event bus.
- Publish queue messages only after the database transaction commits.

## Working style
- Do only the current phase. Show a short plan before editing.
- Every feature ships with tests. Never weaken or delete a test to make it pass.
- Integration tests use the test database only.
- After changes, run `./mvnw verify` and report the real output.
- Add each prompt and its outcome to `PROMPTS.md`.