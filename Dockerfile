# Runtime image only: build the jar first with ./gradlew bootJar (CI does the same).
FROM eclipse-temurin:21-jre

RUN groupadd --system --gid 10001 gateway \
 && useradd --system --uid 10001 --gid gateway --no-create-home --shell /usr/sbin/nologin gateway

WORKDIR /app
COPY --chown=gateway:gateway build/libs/clingrove-api-gateway.jar app.jar

USER gateway:gateway

# 8080 traffic; 8081 management (actuator, A8) stays internal to the cluster.
EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=3s --start-period=30s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8081/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
