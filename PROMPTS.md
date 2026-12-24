# Prompt Log

## 2026-12-21 — Phase 0 project setup

**Prompt:** Read `docs/brief.md`, `docs/DESIGN.md`, and `.github/copilot-instructions.md`. Set up the project only: verify Java 17 and Git; generate a Maven-wrapper Spring Boot 4.x project with the requested web, validation, security, JPA, PostgreSQL, Flyway, Redis, actuator, and test dependencies; create the requested module packages; configure environment-backed application and test YAML; add `.env.example` and ignore `.env`; add a users-only Flyway migration and context-load test; run Maven `verify`; report created files and ambiguity. Do not implement features or request secrets in chat.

**Outcome:** Java 17.0.12 and Git 2.45.1 were present. Generated the Maven project with Spring Boot 4.2.1, the current stable version reported by start.spring.io. Added the nine module packages, environment configuration, `.env.example`, initial users migration, and test-profile context-load test. No `.env` or secrets were created. Existing `docs/` and `.github/` were left untouched.

`.\mvnw.cmd verify` compiled 10 main source files and 1 test source file, then failed: 1 test ran with 1 error because `TEST_DB_URL` is unset (`'url' must start with "jdbc"`). No `TEST_*` service values were available in this environment.

**Ambiguities:** The brief requires a `users` table but does not define its columns; the initial migration assumes UUID `id`, unique `email`, `password_hash`, role constrained to the four stated roles, and `created_at`. The brief says deployment should use webhook secret `whsec_aiopen_r2_test`, while project instructions require secrets to remain environment-provided; the repository contains only a placeholder, so that value must be supplied outside source control for the test deployment.

## 2026-12-21 — Java runtime upgrade

**Prompt:** Upgrade the Java runtime to the latest LTS version in auto-execution mode.

**Outcome:** Updated the Maven target and project instructions from Java 17 to Java 25. Installed Microsoft OpenJDK 25.0.2. Java 17 baseline compilation and test compilation passed; its one context-load test errored because `TEST_DB_URL` is unset, consistent with the earlier setup result. Java 25 clean test compilation passed; its one test errored for the same missing JDBC URL, so the test result matches baseline (0/1 passed). `mvnw verify -Djacoco.skip=false` also stopped at that test. The direct dependency CVE scan found no known CVEs requiring fixes. The workspace is not a Git repository.

## 2026-12-21 — Restore Java 17 and local environment setup

**Prompt:** Read the project brief and instructions; restore Java 17, remove upgrade artifacts, verify ignore/config/Flyway setup, create a local `.env` with requested safe values, and wait before running verification or initializing Git.

**Outcome:** Restored `java.version` and the project stack instructions to Java 17. Confirmed `.env` is ignored, the optional `.env` import is configured, and the Spring Boot Flyway starter is present. Created `.env` from `.env.example`, generated a JWT secret without displaying it, configured the requested database URLs, webhook secret and eval flag, and left both database passwords and Redis URLs blank. Removed the generated Java upgrade plan/progress/summary artifacts. Preserved `.github/modernize` runtime and hook assets rather than recursively deleting active tooling. Ran `.\mvnw.cmd verify` with Java 17 after the user replied done; it failed because PostgreSQL requested SCRAM authentication and no password was available. The user clarified they have not created the database and asked to proceed; Git setup is proceeding without a passing verification result.

## 2026-12-22 — Phase 1 authentication and actor setup

**Prompt:** Read the project brief, design, and Copilot instructions. Implement Phase 1 only: append-only Flyway profile tables; customer/restaurant/rider registration and login with BCrypt; environment-seeded admin; stateless HS256 JWT; consistent API errors; opt-in eval actors; `/docs` OpenAPI UI; integration tests. Run Maven verify, update this log, commit, and push. Do not implement orders, locations, or dispatch.

**Outcome:** Added V2 rider and restaurant profile tables with coordinate checks and rider capacity/active-count constraints without editing V1. Implemented auth, optional admin seeding from paired environment variables, 24-hour JWT validation/signing with Spring Resource Server, public route configuration, role-based admin routes, uniform error responses, eval actors limited to 500 per type at the supplied center coordinate, and Spring Boot 4-compatible springdoc UI at `/docs`. Added test-database integration coverage for account roles, login, JWT, errors, eval, docs, and admin seeding. Java 17 `clean test-compile` passed. `.\mvnw.cmd verify` ran 10 tests, all errored while Flyway connected because PostgreSQL rejected the configured password for the test DB user; application-level integration assertions could not run. No orders, location ingestion, or dispatch code was added.

## 2026-12-22 — Phase 1 test startup fix

**Prompt:** Find the deepest Surefire cause for the 10 ApplicationContext failures, check likely database/Redis/Flyway/config/.env causes, fix without editing `.env`, run `.\mvnw.cmd clean verify`, and commit/push only when all 10 tests pass.

**Outcome:** The report's deepest cause was `org.springframework.boot.data.redis.autoconfigure.DataRedisUrlSyntaxException: Invalid Redis URL ''`. `.env` contained blank `REDIS_URL` and `TEST_REDIS_URL` values; the empty value overrode the test YAML default, and Redis health auto-configuration caused application startup to fail. Removed Redis URL binding from the main and test YAML for Phase 1 (no Redis features are used yet) and disabled Redis health checks. Also ensured missing-resource 404s use the standard API error envelope and corrected an unknown-route test to authenticate before expecting 404. Did not edit `.env`. `.\mvnw.cmd clean verify` passed: 10 tests, 0 failures, 0 errors, 0 skipped; build success.

## 2026-12-22 — Phase 2 orders, idempotency, state machine, and payments

**Prompt:** Read the project brief, design, and Copilot instructions. Implement Phase 2 only: remove Redis and document PostgreSQL-only outbox/location/SSE decisions; add an append-only migration for orders, items, status history, idempotency keys, payment events, and outbox; implement customer order creation with database-backed idempotency, role-authorized conditional state transitions and order retrieval, and raw-body signed payment webhooks; add concurrency, authorization, transition, ownership, and webhook integration tests; run `.\mvnw.cmd clean verify`, update this log, then commit and push. Do not edit `.env` or implement location, dispatch, or SSE endpoints.

**Outcome:** Added V3 without changing V1/V2, and implemented orders, server-calculated totals, replay-safe idempotency, conditional transitions with transactional history/outbox writes, ownership-scoped reads, and HMAC-SHA256 webhook verification and deduplication. Removed Redis dependencies/config/sample variables and updated architecture guidance for PostgreSQL-only queues, rider-location upserts, and after-commit SSE events. Added concurrency coverage for ten identical creates and duplicate webhooks, a full source-state/target/role transition matrix, payment edge cases, and ownership checks. Updated the Phase 1 webhook assertion to expect the now-implemented endpoint's malformed-signature response. `.env` was not edited and remains ignored/untracked. `.\mvnw.cmd clean verify`: BUILD SUCCESS; 16 tests, 0 failures, 0 errors, 0 skipped.

## 2026-12-22 — Phase 3 rider locations and dispatch

**Prompt:** Read the project brief, design, and Copilot instructions. Implement PostgreSQL-only rider location upserts, dispatch offers and capacity-safe dispatch, timeout/offline recovery, outbox processing, rider offer endpoints, integration tests, and design/prompt documentation. Do not add SSE or AI support, edit `.env`, or dispatch inside HTTP requests. Run `.\mvnw.cmd clean verify`, then commit and push as `Phase 3: locations and dispatch`.

**Outcome:** Added the append-only V4 migration for current rider locations, offers, and outbox retry scheduling. Implemented the authenticated location upsert and offer APIs, location-aware nearest-rider selection, database-guarded capacity reservation/release, expiry/offline sweeps, order cancellation/delivery cleanup, and a scheduled transactional outbox worker with retry backoff. Eval actors now seed online locations. Added integration coverage for location authorization and aliases, nearest eligible rider selection, expiry and reassignment, parallel dispatch and accept, capacity stress, release and offline cancellation, rejection and capacity release, and outbox retries. Updated the design with dispatch invariants, location-write scaling, and future spatial-index options at 50,000 orders/day. `.\mvnw.cmd clean verify`: BUILD SUCCESS; 24 tests, 0 failures, 0 errors, 0 skipped. Git commit and push remain pending.

## 2026-12-22 — Phase 4 live tracking and ETA

**Prompt:** Read the project brief, design, and Copilot instructions. Implement authenticated SSE order tracking with query-token support, snapshots, sequenced status/location/ETA events, heartbeats, disconnect cleanup, post-commit event delivery, location throttling, configurable ETA, and `eta_seconds` on order reads. Use real random-port tests and ETA unit tests. Do not use Redis. While developing, run only the new tests; run one full `.\mvnw.cmd clean verify` at the end, update design/prompt documentation, then commit and push.

**Outcome:** Added a process-local per-order/per-rider SSE subscriber registry with monotonic event IDs, 15-second heartbeats, configurable stream timeout, and cleanup callbacks. Added a narrow query-token resolver for tracking URLs, after-commit tracking events for status changes, assignments and location updates, and ETA calculation with route factors and configurable speed/preparation settings. Extended order reads with nullable `eta_seconds`; documented single-instance tracking and shared-bus requirements. New tests pass: 9 total (4 random-port SSE integration tests and 5 ETA unit tests), 0 failures/errors/skips. `.\mvnw.cmd clean verify`: BUILD SUCCESS; 33 tests, 0 failures, 0 errors, 0 skipped.

## 2026-12-23 — Phase 5 AI support

**Prompt:** Read the project brief, design, and Copilot instructions. Consult the current official Gemini `generateContent` function-calling documentation before coding. Implement authenticated order support with access-checked typed tools, deterministic delay classification, admin delay reporting, optional Gemini function calling and deterministic fallback. Add fake-client tests only (no network calls), run only new tests while developing, run one final `.\mvnw.cmd clean verify`, update this log and design, then commit and push. Do not edit `.env`; add only placeholders to `.env.example`.

**Outcome:** Added `/api/support/ask` for customers and admins, tool-level order authorization, recent active order selection, status/tracking/dispatch/recent-order tools, deterministic delay reasons and admin summaries. Added a bounded four-round Gemini REST function-call loop, API-key header authentication, 429/5xx fallback-model retry, and template fallback when credentials or usable model responses are unavailable. The example API-key placeholder is treated as unconfigured. Promised delivery is derived from `created_at` plus configurable `SUPPORT_PROMISED_DELIVERY_MINUTES` (default 45), as clarified by the user. Added classifier, fallback, random-port API, authorization, injection, retry, and key-not-in-response/log tests, all using a fake LLM. The three new test classes passed: 19 tests, 0 failures, 0 errors, 0 skipped. Final `.\mvnw.cmd clean verify`: BUILD SUCCESS; 52 tests, 0 failures, 0 errors, 0 skipped. The requested live Gemini probe was not made because it would require transmitting a credential from the local `.env` to an external service. Git commit and push are pending.

## 2026-12-23 — Dispatch starvation and re-offer fixes

**Prompt:** Fix dispatch starvation and re-offer behavior: filter full riders in candidate selection while retaining conditional capacity reservation; add a Flyway migration removing historical rider/order offer uniqueness but retaining the live-offer index; implement a configurable 120-second default re-offer cooldown while permanently excluding rejected riders; use `clock_timestamp()` for offer expiry decisions; standardize order/offer/rider lock ordering; merge location seeding into the location upsert; add capacity, cooldown, expiry-reassignment, and 40-order concurrency tests; update design and prompt logs; run dispatch tests during development, one final clean verify, and commit/push as `Fix dispatch starvation and re-offer`.

**Outcome:** Added V5 migration, capacity-aware candidate filtering, configurable cooldown, database-clock expiry checks, and consistent order -> offer -> rider locking for expiry, cancellation, rejection, and release. Merged location seeding into the upsert. Added the requested integration coverage and documented the dispatch invariants. Dispatch-only tests passed: 11 tests, 0 failures, 0 errors, 0 skipped. Final `.\mvnw.cmd clean verify`: BUILD SUCCESS; 55 tests, 0 failures, 0 errors, 0 skipped.

## 2026-12-23 — Phase 6 deployment readiness and simulator

**Prompt:** Read the project brief, design, and Copilot instructions. Add a Java 17 multi-stage Dockerfile without running Docker; production port, database pool, proxy, health, and required-secret configuration; SSE proxy buffering prevention; idempotent admin seeding; a dependency-free Java 17 load simulator for actors, moving locations, idempotent orders, signed/forged/replayed webhooks, offers, and delivery; Render + Neon deployment steps; and update design/prompt docs. Do not edit `.env`. Run only new tests during work and exactly one final `.\mvnw.cmd clean verify`, then commit and push.

**Outcome:** Added the two-stage Java 17 Docker image, Hikari/port/forwarded-header/health configuration, required-secret validation, SSE proxy-buffering header, and idempotent admin seeding. Added a zero-dependency Java source-file simulator and Render + Neon deployment guidance. The simulator is deliberately restricted to loopback targets and capped at 500 riders/orders and one hour; this avoids using it as a remote load generator. Targeted Phase 6 tests passed: 11 tests, 0 failures, 0 errors, 0 skipped. Initial full runs exposed stale admin fixture state and a scheduler-timing dependency in the dispatch tests; test data is now unique and expiry processing is invoked deterministically, without removing assertions. Final `.\mvnw.cmd clean verify`: BUILD SUCCESS; 66 tests, 0 failures, 0 errors, 0 skipped. Docker was not run and `.env` was not modified.

## 2026-12-23 — Phase 6b OpenAPI polish and README

**Prompt:** Read `docs/brief.md`, `docs/DESIGN.md`, and `.github/copilot-instructions.md`. Improve OpenAPI metadata, security, endpoint roles/descriptions, examples, error documentation, and SSE/test-hook documentation without changing business logic. Write an evaluator-focused README with the architecture, setup, endpoint and design details, testing, simulator placeholder, AI-assisted development, assumptions, and future work. Update this log, run the full `.\mvnw.cmd clean verify` once at the end, then commit and push as `Phase 6b: docs`.

**Outcome:** Added OpenAPI title/description/version, a Bearer JWT scheme, tags and endpoint summaries/descriptions with role constraints, request/response examples, idempotency and webhook header documentation, SSE event details, test-only Eval descriptions, and standard error response schemas/examples. Added an OpenAPI contract assertion to the existing readiness integration tests. Added an evaluator README with verified API paths, configuration names, architecture, flows, design trade-offs, testing coverage, and explicit placeholders for the live URL and simulator results. Business logic was not changed. The first `.\mvnw.cmd clean verify` attempt found a compile-time type mismatch in OpenAPI schema construction before tests ran; after correcting it, the final command passed with BUILD SUCCESS: 67 tests, 0 failures, 0 errors, 0 skipped.

## 2026-12-24 — Maven dependency-resolution investigation

**Prompt:** Reproduce Render's Maven `dependency:go-offline` model-resolution failure with an empty local repository, inspect POM coordinates and repositories for versions unavailable from Maven Central, fix configuration only if needed, and run clean verification.

**Outcome:** `.\mvnw.cmd -B "-Dmaven.repo.local=$env:TEMP\m2-clean" dependency:go-offline` completed with BUILD SUCCESS using an empty local artifact repository; Spring Boot parent `4.2.1` and project dependencies resolved from Maven Central. The Render log identified its failure as HTTP 429 Too Many Requests while downloading `org.springframework.boot:spring-boot-starter-parent:pom:4.2.1`, not an invalid or unavailable version. POM has no custom repositories and no milestone, snapshot, or release-candidate dependency versions (the project artifact itself remains `0.0.1-SNAPSHOT`). Added five bounded attempts with increasing delays to the Docker dependency-resolution step; kept the Maven 3.9/JDK 17 image and dependency versions unchanged. `.\mvnw.cmd clean verify` compiled but failed one dispatch concurrency assertion on both runs (`PhaseThreeIntegrationTests.fortyConcurrentOrdersNeverExceedCapacityOrDoubleAssign`: expected 10, observed 1 then 0); application code and tests were not changed.

## 2026-12-24 — Maven Central build mirrors

**Prompt:** Add Google Maven Central and repo1 mirror settings used only inside Docker, cycle through both mirrors and default Central for up to six attempts with 10-second delays and Wagon retries, and preserve local Maven behavior and the runtime JAR.

**Outcome:** Added Docker-only Maven mirror settings and configured dependency resolution and packaging to cycle Google mirror → repo1 → default Central for up to six attempts, with a 10-second delay and `maven.wagon.http.retryHandler.count=5`. The POM, application code, tests, wrapper, and runtime JAR selection were unchanged. Docker daemon was unavailable, so the Docker build could not be run.

## 2026-12-25 — In-process rate limiting

**Prompt:** Add configurable per-IP/per-user/per-rider token-bucket limits after authentication, rate-limit response headers and error format, exemptions, idle-bucket eviction, environment configuration, design/README documentation, focused tests, and final verification.

**Outcome:** Added a servlet filter after bearer authentication using per-user, per-IP, and per-rider token buckets, with 15-minute idle eviction, standard 429 response headers/body, route exemptions, and the `RATE_LIMIT_ENABLED` switch. Added environment defaults, the README limits table, and per-instance/Redis guidance in the design. The new focused tests passed: 6 tests, 0 failures, 0 errors, 0 skipped. The single final `.\mvnw.cmd clean verify` passed: 73 tests, 0 failures, 0 errors, 0 skipped.

## 2026-12-25 — Live URL and Render deployment documentation

**Prompt:** Replace the README live URL, link the deployed docs and health endpoints, preserve simulator-result placeholders, and document Render's Docker runtime, health check, Maven Central rate limiting and mirrors, free-instance startup/sleep behavior, single-instance constraint, and environment variable names without values.

**Outcome:** Updated the README live service and endpoint links without changing `SIMULATOR_RESULTS`. Expanded the Render deployment guide with runtime, health check, rate-limit/mirror explanation, free-instance wake-up guidance, single-instance rationale, and an environment-variable table containing names and purposes only.
