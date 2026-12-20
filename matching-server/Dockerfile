# =========================================================================
# Multi-stage Dockerfile cho matching-server (tối ưu cho Koyeb / Render 512MB RAM)
# Work directory trên Koyeb: matching-server
# =========================================================================

# Stage 1: Build Spring Boot executable JAR
FROM maven:3.9.6-eclipse-temurin-17-alpine AS builder
WORKDIR /build

COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q clean package -DskipTests

# Stage 2: Minimal JRE 17 runtime (< 512MB RAM friendly)
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

RUN apk add --no-cache tzdata \
    && addgroup -S appgroup && adduser -S appuser -G appgroup \
    && mkdir -p /app/chat-media-storage /app/chat-archive \
    && chown -R appuser:appgroup /app

COPY --from=builder /build/target/*.jar /app/app.jar
USER appuser

ENV PORT=8080 \
    TZ=Asia/Ho_Chi_Minh \
    APP_UDP_ENABLED=false \
    APP_SEED_DEMO_USERS=false \
    APP_DEMO_SIMULATION_ENABLED=false \
    APP_ADMIN_METRICS_ENABLED=false \
    DB_POOL_MAX=5 \
    JPA_DDL_AUTO=validate \
    JAVA_TOOL_OPTIONS="-Xms96m -Xmx280m -XX:MaxMetaspaceSize=128m -XX:+UseSerialGC -Duser.timezone=Asia/Ho_Chi_Minh -Djava.security.egd=file:/dev/./urandom"

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${PORT}/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
