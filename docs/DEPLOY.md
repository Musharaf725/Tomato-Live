# Production deployment

## Render + Neon

1. Create a PostgreSQL database in Neon and a Docker web service in Render
   connected to this repository. Render builds the root `Dockerfile`.
2. Configure the environment variables in Render. Use the Neon JDBC connection
   with SSL enabled, and keep credentials in Render's environment settings,
   never in the repository. The table lists names and purposes only; supply
   values through Render's environment settings.

   | Variable | Purpose |
   |---|---|
   | `DB_URL` | Neon PostgreSQL JDBC connection |
   | `DB_USERNAME` | Application database user |
   | `DB_PASSWORD` | Application database password |
   | `JWT_SECRET` | High-entropy JWT signing secret (at least 32 characters) |
   | `WEBHOOK_SECRET` | HMAC secret for payment webhook verification |
   | `EVAL_ENABLED` | Controls availability of the evaluation actor hook |
   | `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Optional initial admin account |
   | `GEMINI_API_KEY` | Optional support model credential |
   | `GEMINI_MODEL` | Support model identifier |
   | `SCHEDULERS_ENABLED` | Controls outbox and dispatch workers |
   | `PORT` | HTTP port; supplied by Render |
   | `DB_POOL_SIZE` | Hikari maximum pool size |
   | `DISPATCH_RADIUS_KM`, `OFFER_TTL_SECONDS` | Dispatch distance and offer expiry |
   | `LOCATION_OFFLINE_SECONDS`, `DISPATCH_POLL_MS` | Rider availability and worker polling |
   | `SUPPORT_LLM_TIMEOUT_SECONDS`, `GEMINI_MODEL_FALLBACK` | Support model timeout and fallback |
3. Use the **Docker** runtime. Set Render's health check path to
   `/actuator/health`. Flyway applies migrations on startup; `/docs` is also
   publicly available.
4. Build environment notes:
   - Render's shared build IPs received HTTP 429 from Maven Central fetching the Spring Boot parent.
   - Docker builds retry via the Google mirror, repo1, then Central; local Maven settings are unchanged.
5. Startup on the free instance took about two minutes, and free instances
   sleep when idle. Wake the service before testing and allow startup to finish.
6. Run a **single instance**: the SSE registry and schedulers are in-process.
   Multi-instance deployment requires shared event delivery and scheduler
   coordination before scaling out.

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
