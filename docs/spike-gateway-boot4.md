# Spike: Spring Cloud Gateway on Spring Boot 4 (CLG-97)

Date: 2026-11-29. The spike project was a throwaway build in a temp folder and is not committed.
It was a reactive (WebFlux) gateway with one route, `/echo/**`, that forwards to a local HTTP
server. It used `clingrove-platform-core` and `clingrove-platform-error` only.

## Result

| # | Question | Result |
|---|----------|--------|
| Q1 | Spring Cloud train for our Boot version | **PASS**: Spring Boot **4.0.10** + Spring Cloud **2025.1.5** (Oakwood) |
| Q2 | Gateway starter and property prefixes | **PASS**: `spring-cloud-starter-gateway-server-webflux`, prefix `spring.cloud.gateway.server.webflux.*` |
| Q3 | Platform core + error in a WebFlux app | **PASS**: the app starts and there is no servlet or Web MVC dependency |
| Q4 | Bucket4j for Java 21, in-memory | **PASS**: `com.bucket4j:bucket4j_jdk17-core:8.23.0` |
| Q5 | Turn off the actuator `gateway` endpoint | **PASS**: `management.endpoint.gateway.access=none` |
| Q6 | Build plugin for Boot apps? | **Only `com.clingrove.library`**: there is no Boot application plugin |

Q1 and Q3 pass, so there are no blockers.

## Versions used

| Item | Version | Source |
|------|---------|--------|
| Java | 21.0.11 (Gradle toolchain 21) | local JDK |
| Gradle | 9.9.2 (wrapper, same as the platform libs) | `clingrove-platform-core/gradle/wrapper` |
| Spring Boot | 4.0.10 | `springBootVersion` in `clingrove-platform-core` v1.0.0 |
| Spring Cloud | 2025.1.5 (Gateway 5.0.5, Commons 5.0.5) | Maven Central |
| Reactor Netty | 1.3.9 (managed by Boot) | `gradle dependencies` |
| Clingrove BOM | `com.clingrove:clingrove-platform-dependencies:2026.1.1` | GitHub Packages |
| clingrove-platform-core / -error | 1.0.0 / 1.0.0 (from the BOM) | GitHub Packages |
| Bucket4j | `bucket4j_jdk17-core` 8.23.0 | Maven Central |

## Q1: Spring Cloud release train: PASS

- **Finding:** the published POM `clingrove-platform-dependencies-2026.1.1.pom` (GitHub Packages)
  does **not** manage Spring Boot.
  - Its only constraints are the six Clingrove libs: core 1.0.0, error 1.0.0, http 1.0.0,
    messaging 1.0.0, data 1.1.0 and audit 1.0.0.
  - The POM has no `spring-boot` entries.
  - This is on purpose. Its `build.gradle` says: *"Deliberately does NOT import the Spring Boot
    BOM: services choose their Spring Boot version."*
- **Reference Boot version:** 4.0.10. `clingrove-platform-core` v1.0.0 compiles its optional
  auto-configuration against `spring-boot-dependencies:4.0.10`, as a compileOnly dependency, so
  it is not in the published POM. `clingrove-platform-error` 1.0.0 has no dependencies at all.
  4.0.10 is also the latest 4.0.x release on Maven Central.
- **Compatible train:** **2025.1.x "Oakwood"**, which supports Boot 4.0.x and 4.1.x
  (4.1.x from 2025.1.2). Its latest release is **2025.1.5**.
- **Evidence:**
  - Boot 4.0.10 + Cloud 2025.1.5 resolved, started (`Started GatewaySpikeApplication in 4.4 s`,
    `Netty started on port 18080`) and served the route.
  - Counter-check with Cloud **2026.0.0** (Gateway 5.1.0): it upgrades `spring-boot` from 4.0.10
    to 4.2.0 through dependency resolution, and the app then **fails to start** (`APPLICATION
    FAILED TO START`, `httpHandler` bean). 2026.0.x targets a newer Boot line (spring.io has no
    compatibility row for it yet). Do not use it with Boot 4.0.x.
- **Gradle (Groovy DSL):**
  ```groovy
  implementation platform('org.springframework.boot:spring-boot-dependencies:4.0.10')
  implementation platform('org.springframework.cloud:spring-cloud-dependencies:2025.1.5')
  implementation platform('com.clingrove:clingrove-platform-dependencies:2026.1.1')
  ```
- Links:
  - https://spring.io/projects/spring-cloud (table "Release train Spring Boot compatibility")
  - https://github.com/spring-cloud/spring-cloud-release/wiki/Supported-Versions
  - https://spring.io/projects/generations
  - https://github.com/spring-cloud/spring-cloud-release/releases

## Q2: Starter and property prefixes: PASS

- Starter: **`org.springframework.cloud:spring-cloud-starter-gateway-server-webflux`**.
  - Its version comes from the Spring Cloud BOM.
  - It brings `spring-cloud-gateway-server-webflux:5.0.5`, `spring-boot-starter-webflux` and
    Reactor Netty.
  - The old `spring-cloud-starter-gateway` name is not used on Gateway 5.
- All server properties live under **`spring.cloud.gateway.server.webflux.`**. The old
  `spring.cloud.gateway.*` prefix is not used.
- The properties below were checked against the `spring-configuration-metadata.json` in
  `spring-cloud-gateway-server-webflux-5.0.5.jar`. The app started with all of them set and
  logged no deprecation warnings.

| Concern | Property |
|---------|----------|
| Routes | `spring.cloud.gateway.server.webflux.routes` |
| Default filters | `spring.cloud.gateway.server.webflux.default-filters` |
| HTTP client connect timeout (ms) | `spring.cloud.gateway.server.webflux.httpclient.connect-timeout` |
| HTTP client response timeout (Duration) | `spring.cloud.gateway.server.webflux.httpclient.response-timeout` |
| Trusted proxies (regex) | `spring.cloud.gateway.server.webflux.trusted-proxies` |

Configuration used in the spike. With it, `GET /echo/hi.txt` returned 200 with the upstream body
and the header `X-Spike: gw`:

```yaml
spring:
  application:
    name: gw-spike          # required by clingrove-platform-core (see Q3)
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: echo
              uri: http://localhost:18081
              predicates: [ "Path=/echo/**" ]
              filters: [ "StripPrefix=1" ]
          default-filters: [ "AddResponseHeader=X-Spike, gw" ]
          httpclient:
            connect-timeout: 2000
            response-timeout: 5s
          trusted-proxies: 10\.0\.0\..*
```

Links:
- https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux.html
- https://docs.spring.io/spring-cloud-gateway/reference/appendix.html (configuration properties)
- https://github.com/spring-cloud/spring-cloud-gateway/releases

## Q3: core + error on a WebFlux classpath: PASS

- **Startup:** the app starts as a reactive app on Netty. platform-core's structured logging is
  active: each JSON log line carries `service`, `correlationId`, `orgId` and `userId`.
- **Requirement found:** `clingrove-platform-core` fails startup when `spring.application.name`
  is missing: `IllegalStateException: Clingrove services must set 'spring.application.name'`.
  The gateway must set it.
- **Published POMs:** core 1.0.0 depends only on `org.slf4j:slf4j-api:2.0.17`. error 1.0.0 has no
  dependencies.
- **`gradle dependencies --configuration runtimeClasspath`:** none of these are present:
  `spring-webmvc`, `spring-boot-starter-web`, `spring-boot-starter-tomcat`, `jakarta.servlet`,
  Jetty or Undertow.
- **The one Tomcat artifact is harmless:** `org.apache.tomcat.embed:tomcat-embed-el:11.0.27`
  (Jakarta Expression Language only, no servlet container).
  - Path: `spring-cloud-gateway-server-webflux` → `spring-boot-starter-validation` →
    `spring-boot-validation` → `tomcat-embed-el`.
  - It comes from the gateway starter itself, not from the Clingrove libs.

## Q4: Bucket4j, Java 21, in-memory: PASS

- Artifact: **`com.bucket4j:bucket4j_jdk17-core:8.23.0`** (latest on Maven Central, 2026-11-22).
  - The `_jdk17` line is the build for Java 17 and later, so it runs on Java 21.
  - The old unsuffixed `com.bucket4j:bucket4j-core` stopped at 8.10.1 (2024).
  - `bucket4j_jdk17-core` is the in-memory core and needs no other module. Do not add
    `-redis`, `-hazelcast` or the other distributed modules.
- Bucket4j is not managed by the Boot or Cloud BOMs, so the gateway has to pin the version.
- Smoke test in the spike: a bucket with capacity 2 → `tryConsume x3: true true false`.
- Links:
  - https://bucket4j.com/ (reference, "Java compatibility matrix")
  - https://github.com/bucket4j/bucket4j/releases

## Q5: Turn off the actuator gateway endpoint: PASS

- Property: **`management.endpoint.gateway.access=none`**. Boot 4 uses the `access` model
  (`none` / `read-only` / `unrestricted`). The older `management.endpoint.gateway.enabled`
  property is deprecated (since Boot 3.4) and is not used.
- Evidence, with `management.endpoints.web.exposure.include=health,gateway`:
  - `access=none`: `GET /actuator/gateway/routes` returns **404**, and `/actuator` lists only
    `health`.
  - `access=unrestricted`: the same request returns **200**.
- Link: https://docs.spring.io/spring-boot/reference/actuator/endpoints.html (Controlling access
  to endpoints)

## Q6: Does `clingrove-build-plugin` cover Boot apps? Only `com.clingrove.library`

- `../clingrove-build-plugin/build.gradle` (v1.0.0) registers a single plugin:
  `id = 'com.clingrove.library'`, `implementationClass = 'com.clingrove.build.LibraryPlugin'`.
  `src/main/java/com/clingrove/build/` holds only `LibraryPlugin.java`.
- That plugin is for libraries: `java-library`, Javadoc and source JARs, `maven-publish` to
  GitHub Packages, JaCoCo and CycloneDX.
- There is **no Boot application plugin**. The gateway's `build.gradle` must set up
  `org.springframework.boot`, the Java 21 toolchain and the BOMs itself, unless an application
  plugin is added to `clingrove-build-plugin` later (a separate task).

## Consequences for the gateway build

1. Gradle Groovy DSL, Java 21 toolchain, `org.springframework.boot` plugin 4.0.10. No
   `com.clingrove.library`.
2. BOMs: `spring-boot-dependencies:4.0.10`, `spring-cloud-dependencies:2025.1.5`,
   `clingrove-platform-dependencies:2026.1.1`.
3. Dependencies:
   - `spring-cloud-starter-gateway-server-webflux`
   - `clingrove-platform-core` and `clingrove-platform-error`
   - `com.bucket4j:bucket4j_jdk17-core:8.23.0`
   - `spring-boot-starter-actuator`
4. Repositories: Maven Central, plus GitHub Packages for `clingrove-platform-dependencies`,
   `clingrove-platform-core` and `clingrove-platform-error`. Use one URL per repo, with
   `gpr.user` / `gpr.key` credentials and `includeGroup 'com.clingrove'`.
5. Set `spring.application.name` and `management.endpoint.gateway.access=none`.
