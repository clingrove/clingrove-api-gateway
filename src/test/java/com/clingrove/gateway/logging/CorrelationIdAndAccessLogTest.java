package com.clingrove.gateway.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.clingrove.gateway.security.TestJwks;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** Correlation ID (A5) and access log (A7) for CLG-105, with a mock downstream. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
@ExtendWith(OutputCaptureExtension.class)
class CorrelationIdAndAccessLogTest {

    private static final String HEADER = CorrelationIdFilter.HEADER;

    private static final AtomicReference<String> downstreamId = new AtomicReference<>();
    private static final AtomicReference<String> mdcInGatewayFilter = new AtomicReference<>();

    // Mock downstream: records the correlation header it receives.
    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                downstreamId.set(req.requestHeaders().get(HEADER));
                return res.header("Content-Type", "application/json")
                        .sendString(Mono.just("{\"echo\":true}"));
            })
            .bindNow();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
        registry.add("ECHO_STUB_URI", () -> "http://127.0.0.1:" + downstream.port());
    }

    @AfterAll
    static void stopDownstream() {
        downstream.disposeNow();
    }

    /** A gateway filter that records what a gateway log line would see in MDC. */
    @TestConfiguration
    static class MdcProbe {
        @Bean
        GlobalFilter mdcProbeFilter() {
            return (exchange, chain) -> Mono.just(exchange)
                    .doOnNext(e -> mdcInGatewayFilter.set(MDC.get("correlationId")))
                    .flatMap(chain::filter);
        }
    }

    @Value("${local.server.port}")
    int serverPort;

    @BeforeEach
    void reset() {
        downstreamId.set(null);
        mdcInGatewayFilter.set(null);
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build();
    }

    private String callEcho(String correlationId) {
        var request = client().get().uri("/api/v1/echo/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestJwks.validToken());
        if (correlationId != null) {
            request = request.header(HEADER, correlationId);
        }
        return request.exchange()
                .expectStatus().isOk()
                .returnResult(String.class)
                .getResponseHeaders().getFirst(HEADER);
    }

    @Test
    void missingIdIsGeneratedAndSentDownstreamAndBack() {
        String returned = callEcho(null);

        assertThat(UUID.fromString(returned).toString()).isEqualTo(returned);
        assertThat(downstreamId.get()).isEqualTo(returned);
    }

    @Test
    void validIdIsKept() {
        String id = UUID.randomUUID().toString();

        String returned = callEcho(id);

        assertThat(returned).isEqualTo(id);
        assertThat(downstreamId.get()).isEqualTo(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-uuid", "12345", "1-1-1-1-1", "' OR 1=1 --",
            "00000000-0000-0000-0000-0000000000000000"})
    void junkIdIsReplaced(String junk) {
        String returned = callEcho(junk);

        assertThat(returned).isNotEqualTo(junk);
        assertThat(UUID.fromString(returned).toString()).isEqualTo(returned);
        assertThat(downstreamId.get()).isEqualTo(returned);
    }

    @Test
    void rejectedRequestAlsoReturnsId() {
        String id = UUID.randomUUID().toString();

        client().get().uri("/api/v1/echo/me")
                .header(HEADER, id)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HEADER, id);
    }

    @Test
    void correlationIdIsInMdcForGatewayLogLines() {
        String id = UUID.randomUUID().toString();

        callEcho(id);

        assertThat(mdcInGatewayFilter.get()).isEqualTo(id);
    }

    @Test
    void accessLineHasPathButNoQueryValues(CapturedOutput output) {
        String id = UUID.randomUUID().toString();
        String token = TestJwks.token(claims -> claims.claim("org_id", "org-42"));

        client().get().uri("/api/v1/echo/me?nationalId=29001011234567&name=Ahmed")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HEADER, id)
                .header(HttpHeaders.COOKIE, "session=cookie-secret-value")
                .exchange()
                .expectStatus().isOk();

        List<String> access = accessLines(output, id);
        List<String> lines = output.getOut().lines().toList();
        assertThat(lines).noneMatch(line -> line.contains("29001011234567"))
                .noneMatch(line -> line.contains("Ahmed"))
                .noneMatch(line -> line.contains("nationalId"))
                .noneMatch(line -> line.contains(token))
                .noneMatch(line -> line.contains("cookie-secret-value"));
        assertThat(access).hasSize(1);
        assertThat(access.getFirst())
                .contains("\"path\":\"/api/v1/echo/me\"")
                .contains("\"method\":\"GET\"")
                .contains("\"status\":200")
                .contains("\"durationMs\":")
                .contains("\"routeId\":\"echo\"")
                .contains("\"userId\":\"test-user\"")
                .contains("\"orgId\":\"org-42\"")
                .contains("\"correlationId\":\"" + id + "\"");
    }

    @Test
    void rejectedRequestIsLoggedWithoutUser(CapturedOutput output) {
        String id = UUID.randomUUID().toString();

        client().get().uri("/api/v1/echo/me?nationalId=29001011234567")
                .header(HEADER, id)
                .exchange()
                .expectStatus().isUnauthorized();

        List<String> access = accessLines(output, id);
        assertThat(access).hasSize(1);
        assertThat(access.getFirst())
                .contains("\"status\":401")
                .contains("\"path\":\"/api/v1/echo/me\"")
                .doesNotContain("29001011234567")
                .contains("\"userId\":null")
                .contains("\"routeId\":null");
    }

    /** The access line is written when the exchange completes, which can be just after the response. */
    private static List<String> accessLines(CapturedOutput output, String correlationId) {
        await().atMost(Duration.ofSeconds(5)).until(() -> !find(output, correlationId).isEmpty());
        return find(output, correlationId);
    }

    private static List<String> find(CapturedOutput output, String correlationId) {
        return output.getOut().lines()
                .filter(line -> line.contains("\"logger_name\":\"clingrove.access\"") && line.contains(correlationId))
                .toList();
    }
}
