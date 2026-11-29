package com.clingrove.gateway.error;

import static com.clingrove.gateway.error.ProblemAssert.assertProblem;
import static com.clingrove.gateway.error.ProblemAssert.title;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.ResponseStatusException;

import com.clingrove.gateway.logging.CorrelationIdFilter;
import com.clingrove.gateway.security.TestJwks;
import com.clingrove.platform.error.api.CommonErrorCodes;
import com.nimbusds.jwt.JWTClaimsSet;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** Problem Details for 401, 403, 404, 413, 500, 503 and 504 (CLG-106), end to end. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "clingrove.rate-limit.anonymous.capacity=10000",   // many anonymous calls from 127.0.0.1
})
@ExtendWith(OutputCaptureExtension.class)
class ProblemDetailsTest {

    // Mock downstream: /slow/** answers after 3 s, everything else at once.
    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                Mono<String> body = Mono.just("{}");
                if (req.uri().startsWith("/slow")) {
                    body = body.delayElement(Duration.ofSeconds(3));
                }
                return res.header("Content-Type", "application/json").sendString(body);
            })
            .bindNow();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
        String uri = "http://127.0.0.1:" + downstream.port();
        route(registry, 0, "echo", uri, "/api/v1/echo/**");
        route(registry, 1, "boom", uri, "/boom/**");
        route(registry, 2, "unknown-host", "http://downstream-missing.invalid", "/unknown-host/**");
        route(registry, 3, "refused", "http://127.0.0.1:1", "/refused/**");
        route(registry, 4, "slow", uri, "/slow/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[4].metadata.response-timeout", () -> "300");
    }

    private static void route(DynamicPropertyRegistry registry, int i, String id, String uri, String path) {
        String prefix = "spring.cloud.gateway.server.webflux.routes[" + i + "].";
        registry.add(prefix + "id", () -> id);
        registry.add(prefix + "uri", () -> uri);
        registry.add(prefix + "predicates[0]", () -> "Path=" + path);
    }

    @AfterAll
    static void stopDownstream() {
        downstream.disposeNow();
    }

    /** Failures raised inside the gateway, with internal details in the exception messages. */
    @TestConfiguration
    static class Failures {
        @Bean
        GlobalFilter failingFilter() {
            return (exchange, chain) -> switch (exchange.getRequest().getPath().value()) {
                case "/boom/413" -> Mono.error(new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                        "Maximum upload size exceeded at secret-db.internal"));
                case "/boom/413-buffer" -> Mono.error(new DataBufferLimitException(
                        "Exceeded limit on max bytes to buffer : 262144"));
                case "/boom/500" -> Mono.error(new IllegalStateException(
                        "Connection to secret-db.internal:5432 failed"));
                default -> chain.filter(exchange);
            };
        }
    }

    @Value("${local.server.port}")
    int serverPort;

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort)
                .responseTimeout(Duration.ofSeconds(20)).build();
    }

    private EntityExchangeResult<byte[]> get(String path, String token, String lang) {
        return client().get().uri(path)
                .headers(h -> {
                    if (token != null) {
                        h.setBearerAuth(token);
                    }
                    if (lang != null) {
                        h.set(HttpHeaders.ACCEPT_LANGUAGE, lang);
                    }
                })
                .exchange()
                .expectBody().returnResult();
    }

    private static String token(Consumer<JWTClaimsSet.Builder> claims) {
        return TestJwks.token(claims);
    }

    static List<Arguments> cases() {
        String expired = token(c -> c.expirationTime(new java.util.Date(System.currentTimeMillis() - 3_600_000)));
        String nurse = token(c -> c.claim("roles", List.of("NURSE")));
        List<Object[]> base = List.of(
                new Object[] {"401 no token", "/api/v1/echo/me", null, 401, CommonErrorCodes.UNAUTHORIZED},
                new Object[] {"401 bad signature", "/api/v1/echo/me", TestJwks.tokenWithBadSignature(), 401,
                        CommonErrorCodes.UNAUTHORIZED},
                new Object[] {"401 expired", "/api/v1/echo/me", expired, 401, CommonErrorCodes.UNAUTHORIZED},
                new Object[] {"401 malformed", "/api/v1/echo/me", "not.a.jwt", 401, CommonErrorCodes.UNAUTHORIZED},
                new Object[] {"403 role", "/api/v1/echo/doctor-only", nurse, 403, CommonErrorCodes.FORBIDDEN},
                new Object[] {"404 no route", "/no/such/route", null, 404, CommonErrorCodes.NOT_FOUND},
                new Object[] {"413 status", "/boom/413", null, 413, CommonErrorCodes.PAYLOAD_TOO_LARGE},
                new Object[] {"413 buffer", "/boom/413-buffer", null, 413, CommonErrorCodes.PAYLOAD_TOO_LARGE},
                new Object[] {"500", "/boom/500", null, 500, CommonErrorCodes.INTERNAL_ERROR},
                new Object[] {"503 refused", "/refused/x", null, 503, CommonErrorCodes.SERVICE_UNAVAILABLE},
                new Object[] {"503 unknown host", "/unknown-host/x", null, 503, CommonErrorCodes.SERVICE_UNAVAILABLE},
                new Object[] {"504 timeout", "/slow/x", null, 504, CommonErrorCodes.SERVICE_UNAVAILABLE});
        return base.stream()
                .flatMap(c -> List.of("en", "ar").stream()
                        .map(lang -> Arguments.of(c[0] + " " + lang, c[1], c[2], c[3], c[4], lang)))
                .toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void errorIsProblemDetails(String name, String path, String token, int status, String code, String lang) {
        assertProblem(get(path, token, lang), status, code, lang);
    }

    @Test
    void unauthorizedChallengeHasNoFailureReason() {
        EntityExchangeResult<byte[]> result = get("/api/v1/echo/me", TestJwks.tokenWithBadSignature(), "en");

        assertThat(result.getResponseHeaders().get(HttpHeaders.WWW_AUTHENTICATE)).containsExactly("Bearer");
    }

    @Test
    void titleEnglishAndArabicDiffer() {
        assertThat(title(CommonErrorCodes.UNAUTHORIZED, "en")).isNotEqualTo(title(CommonErrorCodes.UNAUTHORIZED, "ar"));
        assertThat(title(CommonErrorCodes.UNAUTHORIZED, "en")).startsWith("Please sign in");
        assertThat(title(CommonErrorCodes.UNAUTHORIZED, "ar")).matches(".*\\p{InArabic}.*");
    }

    @Test
    void localeFallsBackToTokenClaimThenDefault() {
        String nurseEn = token(c -> c.claim("roles", List.of("NURSE")).claim("locale", "en"));

        assertProblem(get("/api/v1/echo/doctor-only", nurseEn, null), 403, CommonErrorCodes.FORBIDDEN, "en");
        assertProblem(get("/api/v1/echo/doctor-only", nurseEn, "ar"), 403, CommonErrorCodes.FORBIDDEN, "ar");
        assertProblem(get("/api/v1/echo/doctor-only", nurseEn, "fr"), 403, CommonErrorCodes.FORBIDDEN, "en");
        assertProblem(get("/no/such/route", null, null), 404, CommonErrorCodes.NOT_FOUND, "ar");
    }

    @Test
    void incomingCorrelationIdIsInTheBody() {
        String id = UUID.randomUUID().toString();

        EntityExchangeResult<byte[]> result = client().get().uri("/no/such/route")
                .header(CorrelationIdFilter.HEADER, id)
                .exchange().expectBody().returnResult();

        assertThat(assertProblem(result, 404, CommonErrorCodes.NOT_FOUND, "ar").get("correlationId").asString())
                .isEqualTo(id);
    }

    @Test
    void forbiddenIsLoggedAsAccessDenied(CapturedOutput output) {
        String id = UUID.randomUUID().toString();
        String token = token(c -> c.subject("user-403").claim("org_id", "org-7").claim("roles", List.of("NURSE")));

        client().get().uri("/api/v1/echo/doctor-only?nationalId=29001011234567")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(CorrelationIdFilter.HEADER, id)
                .exchange().expectStatus().isForbidden();

        List<String> lines = deniedLines(output, id);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .contains("\"status\":403", "\"method\":\"GET\"", "\"path\":\"/api/v1/echo/doctor-only\"",
                        "\"userId\":\"user-403\"", "\"orgId\":\"org-7\"", "\"correlationId\":\"" + id + "\"")
                .doesNotContain("nationalId", "29001011234567", token);
    }

    @Test
    void unauthorizedIsLoggedAsAccessDeniedWithoutReason(CapturedOutput output) {
        String id = UUID.randomUUID().toString();

        client().get().uri("/api/v1/echo/me?x=1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestJwks.tokenWithBadSignature())
                .header(CorrelationIdFilter.HEADER, id)
                .exchange().expectStatus().isUnauthorized();

        List<String> lines = deniedLines(output, id);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .contains("\"status\":401", "\"method\":\"GET\"", "\"path\":\"/api/v1/echo/me\"",
                        "\"correlationId\":\"" + id + "\"")
                .doesNotContain("\"userId\":\"", "x=1", "signature", "Jwt");
    }

    private static List<String> deniedLines(CapturedOutput output, String correlationId) {
        return output.getOut().lines()
                .filter(l -> l.contains("ACCESS_DENIED") && l.contains(correlationId))
                .toList();
    }
}
