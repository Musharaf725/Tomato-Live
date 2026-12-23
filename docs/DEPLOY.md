# Production deployment

## Render + Neon

1. Create a PostgreSQL database in Neon and a Docker web service in Render
   connected to this repository. Render builds the root `Dockerfile`.
2. In Render, configure these environment variables. Use the Neon connection
   string with `sslmode=require`; enter the username and password separately
   in the corresponding variables. Keep credentials in Render's environment
   settings, never in the repository.
   - `DB_URL`: Neon JDBC URL, for example
     `jdbc:postgresql://<host>/<database>?sslmode=require`
   - `DB_USERNAME`
   - `DB_PASSWORD`
   - `JWT_SECRET`: at least 32 characters of high-entropy secret material
   - `WEBHOOK_SECRET`: `whsec_aiopen_r2_test` for the supplied webhook test
     integration. Replace it with a provider-issued secret for live payment
     traffic.
   - `EVAL_ENABLED`: `true` for the brief's public test hooks; turn it off
     when those hooks are not needed.
   - `ADMIN_EMAIL`
   - `ADMIN_PASSWORD`
   - `GEMINI_API_KEY`: optional; leave unset to use deterministic support
     responses
   - `GEMINI_MODEL`: model identifier, for example `gemini-2.5-flash`
   - `SCHEDULERS_ENABLED`: `true` to run outbox and dispatch workers
3. Optional operational settings:
   - `PORT`: supplied by Render; defaults to `8080` locally/container-side
   - `DB_POOL_SIZE`: Hikari maximum pool size; defaults to `10`
   - `DISPATCH_RADIUS_KM`, `OFFER_TTL_SECONDS`,
     `LOCATION_OFFLINE_SECONDS`, `DISPATCH_POLL_MS`
   - `SUPPORT_LLM_TIMEOUT_SECONDS`, `GEMINI_MODEL_FALLBACK`
4. Deploy. Flyway applies migrations on startup. `/actuator/health` is public
   and reports component status without health details; `/docs` is public.
5. Keep the service at **one instance**. SSE subscribers are process-local;
   multiple instances require a shared event bus before scaling out. PostgreSQL
   locking and constraints continue to protect persisted dispatch correctness.

The application honors forwarded headers from Render's proxy. The Docker image
runs as a non-root user and sets `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75`.

## Local simulator

Run `java scripts/Simulator.java` from the repository root with the required
`WEBHOOK_SECRET` environment variable. It defaults to 100 riders, 300 orders,
and 120 seconds; use `RIDERS`, `ORDERS`, `DURATION_SECONDS`, and `BASE_URL` to
adjust the run. The simulator intentionally accepts only `localhost`,
`127.0.0.1`, or `::1` and caps the run at 500 riders/orders and one hour.
Start the application locally with the test hooks enabled before running it.
Use `java scripts/Simulator.java --help` for usage or `--check-config` to
validate settings without sending requests. It does not run as a remote
production load test.
