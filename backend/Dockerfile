# ==============================================================================
# SmartTravel Backend — Multi-stage Production Dockerfile (Java 21 LTS)
# Build with a pinned major Maven line; do not depend on an absent wrapper JAR.
# ==============================================================================

# ----- Stage 1: Build Stage (Maven + JDK 21) --------------------------------
FROM maven:3.10.0-eclipse-temurin-27 AS builder

WORKDIR /build

# Copy build descriptor first to preserve dependency cache layers.
COPY pom.xml ./
RUN mvn --batch-mode --no-transfer-progress dependency:go-offline

# Copy application sources and build the executable Spring Boot JAR.
COPY src/ src/
RUN mvn --batch-mode --no-transfer-progress clean package -DskipTests

# ----- Stage 2: Runtime Stage (JRE 21, non-root) ----------------------------
FROM eclipse-temurin:21-jre-jammy AS runner

RUN groupadd -r smarttravel && useradd -r -g smarttravel -d /app -s /sbin/nologin smarttravel

WORKDIR /app
COPY --from=builder /build/target/smarttravel-backend-*.jar app.jar
RUN chown -R smarttravel:smarttravel /app

USER smarttravel
EXPOSE 8080 10000

ENV SPRING_PROFILES_ACTIVE=prod \
    SERVER_PORT=8080 \
    JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=65.0 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"

HEALTHCHECK --interval=20s --timeout=10s --start-period=60s --retries=3 \
    CMD wget -qO- http://localhost:${PORT:-${SERVER_PORT:-8080}}/v1/health/ping | grep -q '"status":"UP"' || wget -qO- http://localhost:${PORT:-${SERVER_PORT:-8080}}/actuator/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -Dspring.profiles.active=${SPRING_PROFILES_ACTIVE} -Dserver.port=${PORT:-${SERVER_PORT:-8080}} -jar app.jar"]
