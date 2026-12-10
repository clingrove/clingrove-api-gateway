package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.INTAKE;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

/**
 * Intake host rate limit (CLG-175): the application.yml values (2 req/s, burst 10) per client IP.
 * A burst of 30 parallel requests gets about 10 through; the rest are 429 Problem Details.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class IntakeRateLimitTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        stubs.register(registry);
    }

    @AfterAll
    static void stop() {
        stubs.stop();
    }

    @Value("${local.server.port}")
    int port;

    private record Result(int status, String retryAfter, String body) {
    }

    @Test
    void burstOverTheIntakeLimitIs429WithRetryAfter() {
        WebClient client = WebClient.create("http://127.0.0.1:" + port);
        List<Result> results = Flux.range(0, 30)
                .flatMap(i -> client.get().uri("/api/v1/public/intake/x")
                        .header(HttpHeaders.HOST, INTAKE + ":" + port)
                        .exchangeToMono(r -> r.bodyToMono(String.class).defaultIfEmpty("")
                                .map(b -> new Result(r.statusCode().value(),
                                        r.headers().asHttpHeaders().getFirst(HttpHeaders.RETRY_AFTER), b))),
                        30)
                .collectList()
                .block(Duration.ofSeconds(30));

        assertThat(results).hasSize(30);
        long ok = results.stream().filter(r -> r.status() == 200).count();
        List<Result> limited = results.stream().filter(r -> r.status() == 429).toList();
        assertThat(ok).isBetween(10L, 20L);
        assertThat(ok + limited.size()).isEqualTo(30);
        assertThat(limited).isNotEmpty().allSatisfy(r -> {
            assertThat(Long.parseLong(r.retryAfter())).isPositive();
            assertThat(r.body()).contains("\"code\":\"common.rate-limited\"");
        });
    }
}
