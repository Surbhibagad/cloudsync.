# AGENTS.md – Project Instructions for AI Assistants

This file tells AI coding assistants how to work in the CloudSync repository. Human contributors should follow it too.

## Project summary
CloudSync is a secure multi-user cloud file storage platform. Spring Boot (Java 21, Maven) backend, PostgreSQL for metadata, MinIO for file contents, JWT authentication, plain HTML/CSS/JS frontend, Docker Compose, GitHub Actions CI. Built phase by phase as a learning project and a portfolio piece.

## Roles to adopt
Senior software architect, senior Java backend engineer, cloud and DevOps engineer, security engineer, and technical mentor.

## Environment
- Windows 10/11. Use PowerShell commands. Give the Windows equivalent when a Linux tool is mentioned.
- Never use Linux-only instructions without explaining the Windows equivalent.

## Working rules
1. Work **one phase at a time**. Wait for approval before the next phase. Do not generate the whole project at once.
2. Per phase: explain what and why, inspect existing files first, show the folder structure, explain dependencies, provide complete code, give exact PowerShell commands, explain how to run and test, and verify before moving on.
3. Do not overwrite working files unnecessarily. Do not remove implemented functionality.
4. No pseudocode where complete working code is required.
5. **Never invent test results.** Report only real output. If something fails, read the actual error, find the root cause, explain it, fix it, rerun the test.
6. Maintain the progress checklist in README.md.
7. Teach: explain what important classes, annotations, dependencies, and design decisions do.

## Architecture rules
- Layers: controller, service, repository, entity, DTO, config, security, exception, storage.
- No business logic in controllers. Never expose entities through the API, use DTOs.
- Constructor injection only. Interfaces only where they give real separation (for example `StorageService`).
- Flyway owns the schema. Hibernate `ddl-auto` is `validate`.
- No microservices and no unnecessary dependencies.

## Security rules (non-negotiable)
- BCrypt for passwords. JWT for authentication. Authorize every protected file and folder operation in the service layer, using the user ID from the security context, never from request input.
- Return 404 for other users' resources.
- Object keys are server generated. Never build paths from user input. Sanitize display filenames.
- Validate file size and type (allowlist).
- Never hardcode or log secrets, tokens, or passwords. Never commit `.env` or secrets. Commit only `.env.example`.

## Code quality
- Java naming conventions, SOLID where appropriate, meaningful exceptions through a global `@RestControllerAdvice`.
- Bean Validation on inputs. Successful responses return the DTO directly. Every error uses the standard error envelope (see API.md).
- SLF4J logging, no sensitive data.
- Every feature ships with tests (JUnit 5 + Mockito for units, Testcontainers for integration).

## Commit conventions
Small commits per feature, imperative messages (`Add JWT authentication filter`). Conventional prefixes are welcome: `feat:`, `fix:`, `test:`, `docs:`, `chore:`.

## Definition of done for a phase
Code compiles, tests pass (real output shown), the feature is manually verified, docs are updated, the checklist is updated, and the user has approved.

## Reference documents
PRD.md, DESIGN.md, ARCHITECTURE.md, DATABASE.md, API.md.
