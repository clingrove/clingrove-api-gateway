# clingrove-api-gateway

The Clingrove API gateway is the single entry point for client traffic into the Clingrove
services. It is a reactive (WebFlux) Spring Cloud Gateway on Spring Boot 4 and Java 21. It will
handle routing, JWT validation (OAuth2 resource server), default filters, upstream timeouts and
in-memory rate limiting. It uses only `clingrove-platform-core` and `clingrove-platform-error`.

Status: route `echo` (CLG-100): `/api/v1/echo/**` goes to `${ECHO_STUB_URI:http://echo-stub:8080}` with
path and headers unchanged; route `echo-upload` (CLG-107) takes `POST /api/v1/echo/upload` with the
upload limits below. The gateway checks the JWT on `/api/**` (CLG-101) and then the role
rules per route (CLG-102); the upstream checks the JWT again. Host-based routes for the clinic
app and the platform app (CLG-125) are below.

## Host-based routes

From LLD-TA-01 §10.1 (CLG-125) and LLD-PAT-90 §5 / LLD-PAT-02 §4.3-4.4 (CLG-175). Three hosts on
port 8080: the clinic app, the platform app and public patient intake.
Roles come from the token's flat `roles` claim; `/api/**` is deny by default (A3).

| Host | Path | Back end | Auth |
|------|------|----------|------|
| app (`app.localhost`) | `/api/v1/admin/**` | tenant-admin | JWT, role `ORG_ADMIN` (else 403) |
| app | `/api/v1/admin/patient-settings/**` | patient | JWT, role `ORG_ADMIN` |
| app | `POST /api/v1/patients/*/reactivate` | patient | JWT, `RECEPTIONIST` or `ORG_ADMIN` (service checks the rest) |
| app | `/api/v1/patients/**` | patient | JWT, `RECEPTIONIST` all methods; `DOCTOR` GET only |
| app | `POST /api/v1/scan-sessions`, `GET /api/v1/scan-sessions/*` | patient | JWT, role `RECEPTIONIST` (else 403); ID scan, desk side |
| app | `POST /api/v1/scan-sessions/*/upload` | patient | none at the gateway (pairing token checked by patient); body max 8 MB |
| app | `/api/v1/platform/**`, `/api/v1/public/intake/**` | none | 404 (cross-host) |
| app | `/**` (not `/api`) | web-clinic | none (static) |
| platform (`platform.localhost`) | `/api/v1/platform/**` | tenant-admin | JWT, role `SUPER_USER` (else 403) |
| platform | other `/api/**` (e.g. `/api/v1/admin/**`) | none | 404 (cross-host) |
| platform | `/**` (not `/api`) | web-platform | none (static) |
| platform | anything, client IP not allowed | none | 404 (not 403, so the host does not reveal itself) |
| intake (`intake.localhost`) | `/api/v1/public/intake/**` | patient | none; `Authorization` and `X-Clingrove-Org-Id` stripped; 2 req/s burst 10 per client IP (429); body max 64 KB (413) |
| intake | anything else | none | 404 |

- The 404s come from `HostAccessFilter` before authentication, as Problem Details
  `common.not-found`, so they look the same as an unknown path. The role checks are the
  `/api/v1/admin/**` and `/api/v1/platform/**` rules in `clingrove.access-rules`.
- Client IP for the allow-list and the anonymous and intake rate limits: see
  [Client IP behind a proxy](#client-ip-behind-a-proxy).
- The existing filters (correlation ID, client header stripping incl. `X-Clingrove-Org-Id`, rate
  limiting, access log without query string, size limits and timeouts) apply to every route.
- The echo dev routes (`/api/v1/echo/**`) have no Host predicate.

| Property | Env variable | Default |
|----------|--------------|---------|
| `clingrove.gateway.hosts.app` | `GATEWAY_HOST_APP` | `app.localhost` |
| `clingrove.gateway.hosts.platform` | `GATEWAY_HOST_PLATFORM` | `platform.localhost` |
| `clingrove.gateway.hosts.intake` | `GATEWAY_HOST_INTAKE` | `intake.localhost` |
| `clingrove.gateway.backends.tenant-admin` | `TENANT_ADMIN_URI` | `http://tenant-admin:8080` |
| `clingrove.gateway.backends.patient` | `PATIENT_URI` | `http://patient:8080` |
| `clingrove.gateway.backends.web-clinic` | `WEB_CLINIC_URI` | `http://web-clinic:8080` |
| `clingrove.gateway.backends.web-platform` | `WEB_PLATFORM_URI` | `http://web-platform:8080` |
| `clingrove.gateway.platform.allowed-cidrs` | `PLATFORM_ALLOWED_CIDRS` | `127.0.0.1/32,::1/128` (empty = nobody) |
| `clingrove.gateway.platform.trusted-proxies` | `PLATFORM_TRUSTED_PROXIES` | empty (no proxy trusted); used by the platform allow-list and the rate limits |
| `clingrove.gateway.csp.auth-origin` | `CSP_AUTH_ORIGIN` | `http://127.0.0.1:8180` |

### Client IP behind a proxy

`PLATFORM_TRUSTED_PROXIES` (CIDRs, comma-separated) lists the proxies in front of the gateway whose
`X-Forwarded-For` is believed. Despite its name it now covers the platform allow-list **and** the
anonymous and intake rate limits (CLG-256). One resolver (`ClientAddressResolver`) finds the
client IP for all three:

- Connection address not a trusted proxy: that address; `X-Forwarded-For` is ignored.
- Trusted proxy: `X-Forwarded-For` is read from right to left (several header lines count as one
  list) and the first address that is not a trusted proxy is the client. Entries further left are
  written by the client and are never believed.
- No or empty header, or only trusted proxies in it: the connection address.
- IPv4 and IPv6 literals only (`[::1]` brackets allowed); a host name, a port or garbage is an
  invalid entry. No DNS lookup is ever done on a header value.

An invalid entry is handled per caller:

- **Platform allow-list**: refused with 404, even when the proxy's own address is in
  `PLATFORM_ALLOWED_CIDRS`.
- **Rate limits** (anonymous on the app and platform hosts, intake): counted under the connection
  address. Logged-in users are still counted by their JWT `sub`; the limit values are unchanged.

Spring's own forwarded-header handling is off: `server.forward-headers-strategy: none` is set in
`application.yml`. Left unset, Spring Boot turns on `native` by itself on Kubernetes (and Cloud
Foundry, Heroku, SAP, Nomad, Azure App Service), and Reactor Netty then replaces the connection
address with the left-most, client-written `X-Forwarded-For` entry before any gateway filter runs.
The headers sent to the services (`X-Forwarded-For/Host/Proto/Port`) are still written by the
gateway from the real connection (`GatewayForwardedHeadersFilter`).

`clingrove.gateway.csp.auth-origin` is the Keycloak origin the web apps call (OIDC discovery,
token, silent-refresh iframe). It is the only origin added to the Content-Security-Policy, and only
to `connect-src` and `frame-src`. `img-src` also allows `data:` images, for the QR codes the
clinic app draws (ID scan pairing, check-in sheet):
`default-src 'self'; img-src 'self' data:; connect-src 'self' <origin>; frame-src 'self' <origin>; frame-ancestors 'none'; object-src 'none'; base-uri 'self'`.
It must be `scheme://host[:port]` (http or https, no path); missing or invalid stops the gateway
at startup.

Host names are given without a port; routes match `host` and `host:<port>`. A bad CIDR or a
missing host stops the gateway at startup with a message naming the property. In Docker the
gateway sees the bridge address (e.g. `172.x`) for laptop traffic, so set `PLATFORM_ALLOWED_CIDRS`
to match.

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
  `CENTER_ADMIN`, `DOCTOR`, `NURSE`, `RECEPTIONIST`, `BILLING_CLERK`, `LAB`, `SUPER_USER`
  (platform app only).
- Rules are checked at startup: an empty `path`/`methods`/`roles`, an unknown HTTP method or an
  unknown role stops the gateway with a message naming the rule, e.g.
  `Invalid clingrove.access-rules[3]: unknown role(s) [SURGEON] ...`.
- No token or a bad token is still 401; a valid token without a matching rule or role is 403.
- ID scan, desk side: `POST /api/v1/scan-sessions` and `GET /api/v1/scan-sessions/*` allow
  `RECEPTIONIST` only. The phone's `POST /api/v1/scan-sessions/*/upload` is a public path and
  matches neither rule.

## Size limits and timeouts

From A8 (CLG-107). The numbers are starting ASSUMPTIONS; tune them once real traffic is known.

| Limit | Default | Upload routes | Over the limit |
|-------|---------|---------------|----------------|
| Request body | 1 MB (`clingrove.gateway.max-request-size`) | 20 MB (route metadata `max-request-size`) | 413 `common.payload-too-large` |
| Connect to the service | 2000 ms (`spring.cloud.gateway.server.webflux.httpclient.connect-timeout`) | same | 503 `common.service-unavailable` (also when refused / unknown host) |
| Service response | 10 s (`...httpclient.response-timeout`) | 60 s (route metadata `response-timeout`, ms) | 504 `common.service-unavailable` |

An upload route sets both in its metadata, as `echo-upload` in `application.yml` does:

```yaml
- id: echo-upload
  order: -1                     # before the broader route on the same path
  predicates: [ "Path=/api/v1/echo/upload", "Method=POST" ]
  metadata:
    max-request-size: 20MB
    response-timeout: 60000     # ms
```

**Why not the built-in `RequestSize` filter:** a route's own `RequestSize` is added next to a
default one, not instead of it, so a 1 MB default filter would also block uploads; it only checks
`Content-Length`; and its 413 has an empty body instead of Problem Details. `RequestSizeLimitFilter`
(a global filter) does the check instead:

- With `Content-Length`: over the limit is rejected before anything is forwarded.
- **Without `Content-Length` (chunked body): the bytes read are limited, not rejected with 411.**
  The body is counted while it is forwarded; past the route's limit the request fails with 413.
  This keeps chunked clients working and applies to every route, uploads included. The service
  may have received part of the body by then, as a broken request.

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
| 8081 | Management (A8): actuator with only `health` and `info`; the `gateway` endpoint is off (`management.endpoint.gateway.access=none`). Never published: not in `EXPOSE`, no `-p 8081`. |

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
docker run --rm -p 8080:8080 clingrove-api-gateway:local
```

Port 8081 is not published. The image runs as a non-root user and has a `HEALTHCHECK` on `127.0.0.1:8081/actuator/health`.

## Modules

- `dev:echo-stub`: local echo upstream for route tests and local runs (filled in CLG-99).

## CI

`.github/workflows/ci.yml` runs on pull requests and on pushes to `main`: `./gradlew check`,
`docker build` (no push) and gitleaks. It reads GitHub Packages with the org secrets
`GPR_READ_USER` / `GPR_READ_TOKEN`, as in the platform lib repos.

## Release

Pushing a tag `vX.Y.Z` runs `.github/workflows/release.yml` (the shared
`clingrove-build-plugin` service-release workflow), which publishes
`ghcr.io/clingrove/clingrove-api-gateway:X.Y.Z` and `:sha-<short>`.
To check before tagging, from clingrove-infra:

```
scripts/release/release.sh gateway X.Y.Z --dry-run
```

## Design decisions

The gateway follows the E3 decisions **A1-A8** and **G2** (Epic E3 · Gateway on the Clingrove
board). A1: reactive Spring Cloud Gateway with only the core and error libs. A8: actuator on
management port 8081.
