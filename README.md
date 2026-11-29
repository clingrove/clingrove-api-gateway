# clingrove-api-gateway

The Clingrove API gateway is the single entry point for client traffic into the Clingrove
services. It is a reactive (WebFlux) Spring Cloud Gateway on Spring Boot 4 and Java 21. It will
handle routing, JWT validation (OAuth2 resource server), default filters, upstream timeouts and
in-memory rate limiting. It uses only `clingrove-platform-core` and `clingrove-platform-error`.

Status: route `echo` (CLG-100): `/api/v1/echo/**` goes to `${ECHO_STUB_URI:http://echo-stub:8080}` with
path and headers unchanged. The gateway checks the JWT on `/api/**` (CLG-101) and then the role
rules per route (CLG-102); the upstream checks the JWT again.

## Role rules per route

Role checks per route happen at the gateway (LLD-PLT-00 §10); services write no role checks
(except the encounter-note rule, A3). The rules live in one list, `clingrove.access-rules` in
`src/main/resources/application.yml`.

**Deny by default: an `/api/**` request that matches no rule gets 403**, even with a valid token.
So every new endpoint needs a rule, or callers get 403.

To add a rule for a new endpoint, append an entry:

```yaml
clingrove:
  access-rules:
    - path: /api/v1/patients/**        # Ant pattern on the request path
      methods: [GET]                    # GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS, TRACE
      roles: [DOCTOR, NURSE]            # allowed if the user has any of these
```

- The **first** rule whose path and method match decides, so put specific paths before broad
  ones (`/api/v1/patients/export` before `/api/v1/patients/**`).
- Roles come from the token's `roles` claim (`ROLE_<role>`). Valid roles: `ORG_ADMIN`,
  `CENTER_ADMIN`, `DOCTOR`, `NURSE`, `RECEPTIONIST`, `BILLING_CLERK`, `LAB`.
- Rules are checked at startup: an empty `path`/`methods`/`roles`, an unknown HTTP method or an
  unknown role stops the gateway with a message naming the rule, e.g.
  `Invalid clingrove.access-rules[3]: unknown role(s) [SURGEON] ...`.
- No token or a bad token is still 401; a valid token without a matching rule or role is 403.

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
