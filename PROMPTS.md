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
