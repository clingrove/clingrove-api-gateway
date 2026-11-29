# Dev-only echo stub image (clingrove-echo-stub:dev); never pushed.
# Build the jar first: ./gradlew :dev:echo-stub:bootJar, then: docker build -t clingrove-echo-stub:dev dev/echo-stub
FROM eclipse-temurin:21-jre

RUN groupadd --system --gid 10001 echo \
 && useradd --system --uid 10001 --gid echo --no-create-home --shell /usr/sbin/nologin echo

WORKDIR /app
COPY --chown=echo:echo build/libs/clingrove-echo-stub.jar app.jar

USER echo:echo

# 8080 traffic; 8081 management (actuator) stays internal.
EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=3s --start-period=30s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8081/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
