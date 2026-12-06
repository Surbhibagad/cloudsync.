# syntax=docker/dockerfile:1
#
# CloudSync backend image, two stages:
#   1. "build" compiles and packages the application with Maven (JDK + Maven, NOT shipped).
#   2. the runtime image contains only a JRE and the finished jar, runs as a non-root user and
#      carries no build tools, no source code and no secrets.
#
# Build:  docker build -t cloudsync:local .
# Secrets are never baked into the image: every credential is passed as an environment variable at run time.

# ---------- Stage 1: build ----------
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /build

# Dependencies first: this layer is only rebuilt when pom.xml changes, so normal code changes build fast.
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline

COPY src ./src
# Tests run in CI and with "mvn verify" before an image is built, so they are skipped here.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package \
    && cp "$(ls target/*.jar | grep -v '\.original$' | head -n 1)" /build/app.jar

# ---------- Stage 2: runtime ----------
FROM eclipse-temurin:21-jre-alpine

# Pick up security fixes published after the base image was built (CI scans for them).
RUN apk upgrade --no-cache

# A fixed, unprivileged user. It owns nothing except the jar, and has no shell and no home directory content.
RUN addgroup -S -g 10001 cloudsync \
    && adduser -S -u 10001 -G cloudsync -h /app -s /sbin/nologin cloudsync

WORKDIR /app
COPY --from=build --chown=10001:10001 /build/app.jar /app/app.jar

USER 10001:10001
EXPOSE 8080

# Container-aware heap sizing; exit on OutOfMemoryError so the orchestrator restarts a clean process
# instead of leaving a half-dead JVM running.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError"

# Liveness only (no database or storage call), so a short database outage does not get the app killed.
# busybox "wget" ships with this base image; no extra tools are installed.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
    CMD wget -q -O /dev/null http://127.0.0.1:8080/api/v1/health || exit 1

# "exec" makes Java process 1, so "docker stop" delivers SIGTERM to it and Spring shuts down gracefully.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

