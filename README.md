# clingrove-api-gateway

The Clingrove API gateway is the single entry point for client traffic into the Clingrove
services. It is a reactive (WebFlux) Spring Cloud Gateway on Spring Boot 4 and Java 21. It will
handle routing, JWT validation (OAuth2 resource server), default filters, upstream timeouts and
in-memory rate limiting. It uses only `clingrove-platform-core` and `clingrove-platform-error`.

Status: route `echo` (CLG-100): `/api/v1/echo/**` goes to `${ECHO_STUB_URI:http://echo-stub:8080}` with
path and headers unchanged. No gateway security yet: all requests pass, the upstream checks the JWT.

## Versions

From the spike, [docs/spike-gateway-boot4.md](docs/spike-gateway-boot4.md) (CLG-97):

| Item | Version |
|------|---------|
| Java | 21 (Gradle toolchain) |
| Gradle | 9.9.2 (wrapper) |
| Spring Boot | 4.0.10 |
| Spring Cloud | 2025.1.5 (Gateway 5.0.5), starter `spring-cloud-starter-gateway-server-webflux` |
| Clingrove BOM | `com.clingrove:clingrove-platform-dependencies:2026.1.1` |

`clingrove-build-plugin` has only the `com.clingrove.library` plugin, so `build.gradle` applies
`org.springframework.boot` directly (spike Q6).

## Ports

| Port | Use |
|------|-----|
| 8080 | Client traffic (gateway routes) |
| 8081 | Management: actuator, e.g. `/actuator/health` (A8; details in CLG-107). Not exposed in the image. |

## Build

The clingrove BOM and libs come from GitHub Packages. Put a classic PAT with `read:packages` in
`~/.gradle/gradle.properties`:

```properties
gpr.user=<github user>
gpr.key=<token with read:packages>
```

Then:

```sh
./gradlew check      # tests
./gradlew bootJar    # build/libs/clingrove-api-gateway.jar
```

## Run

```sh
./gradlew bootRun
curl http://127.0.0.1:8081/actuator/health     # {"status":"UP",...}
```

With Docker (build the jar first):

```sh
./gradlew bootJar
docker build -t clingrove-api-gateway:local .
docker run --rm -p 8080:8080 -p 8081:8081 clingrove-api-gateway:local
```

The image runs as a non-root user and has a `HEALTHCHECK` on `127.0.0.1:8081/actuator/health`.

## Modules

- `dev:echo-stub`: local echo upstream for route tests and local runs (filled in CLG-99).

## CI

`.github/workflows/ci.yml` runs on pull requests and on pushes to `main`: `./gradlew check`,
`docker build` (no push) and gitleaks. It reads GitHub Packages with the org secrets
`GPR_READ_USER` / `GPR_READ_TOKEN`, as in the platform lib repos.

## Design decisions

The gateway follows the E3 decisions **A1-A8** and **G2** (Epic E3 · Gateway on the Clingrove
board). A1: reactive Spring Cloud Gateway with only the core and error libs. A8: actuator on
management port 8081.
