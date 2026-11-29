package com.clingrove.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;

import com.clingrove.gateway.security.TestJwks;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * Rate limiting (CLG-104) end to end with a mock downstream. Capacities are the application.yml
 * values (user 40, anonymous 20); refill is slowed down here so the bursts are not timing-sensitive.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "clingrove.rate-limit.user.refill-per-second=2",
        "clingrove.rate-limit.anonymous.refill-per-second=1",
})
@ExtendWith(OutputCaptureExtension.class)
class RateLimitTest {

    private static final AtomicInteger downstreamCalls = new AtomicInteger();

    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                downstreamCalls.incrementAndGet();
                return res.header("Content-Type", "application/json").sendString(Mono.just("{}"));
            })
            .bindNow();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
        String uri = "http://127.0.0.1:" + downstream.port();
        // Routes replace the application.yml list: the echo route plus a public (no token) route.
        registry.add("spring.cloud.gateway.server.webflux.routes[0].id", () -> "echo");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].uri", () -> uri);
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[0]", () -> "Path=/api/v1/echo/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].id", () -> "public");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].uri", () -> uri);
        registry.add("spring.cloud.gateway.server.webflux.routes[1].predicates[0]", () -> "Path=/public/**");
    }

    @AfterAll
    static void stopDownstream() {
        downstream.disposeNow();
    }

    @Value("${local.server.port}")
    int serverPort;

    private record Result(int status, String retryAfter) {
    }

    private Mono<Result> call(String path, String sub, String forwardedFor) {
        return WebClient.create("http://127.0.0.1:" + serverPort).get().uri(path)
                .headers(h -> {
                    if (sub != null) {
                        h.setBearerAuth(TestJwks.token(claims -> claims.subject(sub)));
                    }
                    if (forwardedFor != null) {
                        h.set("X-Forwarded-For", forwardedFor);
                    }
                })
                .exchangeToMono(res -> res.releaseBody().thenReturn(new Result(
                        res.statusCode().value(), res.headers().asHttpHeaders().getFirst(HttpHeaders.RETRY_AFTER))));
    }

    private Flux<Result> burst(int count, String path, String sub, boolean spoofForwardedFor) {
        return Flux.range(0, count)
                .flatMap(i -> call(path, sub, spoofForwardedFor ? "10.0.0." + i : null), count);
    }

    private static long count(List<Result> results, int status) {
        return results.stream().filter(r -> r.status() == status).count();
    }

    @Test
    void burstOverLimitGets429ForThatUserOnlyAndRecoversAfterRetryAfter(CapturedOutput output)
            throws InterruptedException {
        int downstreamBefore = downstreamCalls.get();

        // User A: burst of 60, user B: 30 at the same time (below its own capacity of 40).
        List<Result> userA = burst(60, "/api/v1/echo/me?secret=q", "user-a", false).collectList()
                .zipWith(burst(30, "/api/v1/echo/me", "user-b", false).collectList(), (a, b) -> {
                    assertThat(b).as("user B is not affected by user A").allMatch(r -> r.status() == 200);
                    return a;
                })
                .block(Duration.ofSeconds(30));

        assertThat(userA).allMatch(r -> r.status() == 200 || r.status() == 429);
        long ok = count(userA, 200);
        long limited = count(userA, 429);
        assertThat(limited).as("some of user A's burst is rejected").isPositive();
        assertThat(ok).as("about the capacity passes").isBetween(40L, 45L);
        // A refused request never reaches the downstream.
        assertThat(downstreamCalls.get() - downstreamBefore).isEqualTo(ok + 30);

        List<Long> retryAfter = userA.stream().filter(r -> r.status() == 429)
                .map(r -> Long.parseLong(r.retryAfter())).toList();
        assertThat(retryAfter).containsOnly(1L);   // 1 token at 2/s -> 0.5 s, rounded up to 1

        Thread.sleep(retryAfter.get(0) * 1000 + 100);
        assertThat(call("/api/v1/echo/me", "user-a", null).block().status()).isEqualTo(200);

        List<String> lines = rateLimitedLines(output);
        assertThat(lines).hasSize((int) limited);
        assertThat(lines).allSatisfy(line -> assertThat(line)
                .contains("\"keyType\":\"user\"", "\"userId\":\"user-a\"", "\"path\":\"/api/v1/echo/me\"",
                        "\"correlationId\":")
                .doesNotContain("secret", "127.0.0.1", "clientIp"));
    }

    @Test
    void anonymousRequestsAreKeyedByConnectionIpNotForwardedFor(CapturedOutput output) {
        // Each request claims another X-Forwarded-For; all share the one 127.0.0.1 bucket (20).
        List<Result> anonymous = burst(30, "/public/page", null, true).collectList().block(Duration.ofSeconds(30));

        assertThat(count(anonymous, 200)).isBetween(20L, 22L);
        assertThat(count(anonymous, 429)).isPositive();
        assertThat(anonymous).filteredOn(r -> r.status() == 429).allMatch(r -> r.retryAfter() != null);

        // A logged-in user from the same IP has their own bucket.
        assertThat(call("/api/v1/echo/me", "user-c", null).block().status()).isEqualTo(200);

        assertThat(rateLimitedLines(output)).isNotEmpty().allSatisfy(line -> assertThat(line)
                .contains("\"keyType\":\"ip\"", "\"clientIp\":\"127.0.0.1\"", "\"path\":\"/public/page\"")
                .doesNotContain("10.0.0.", "\"userId\":\""));
    }

    private static List<String> rateLimitedLines(CapturedOutput output) {
        return output.getOut().lines().filter(l -> l.contains("RATE_LIMITED")).toList();
    }

    @Test
    void retryAfterIsRoundedUpWithMinimumOne() {
        assertThat(RateLimitFilter.retryAfterSeconds(0)).isEqualTo(1);
        assertThat(RateLimitFilter.retryAfterSeconds(1)).isEqualTo(1);
        assertThat(RateLimitFilter.retryAfterSeconds(1_000_000_000L)).isEqualTo(1);
        assertThat(RateLimitFilter.retryAfterSeconds(1_000_000_001L)).isEqualTo(2);
    }
}
