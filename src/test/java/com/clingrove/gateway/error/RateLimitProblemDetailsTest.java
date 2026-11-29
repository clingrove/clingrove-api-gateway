package com.clingrove.gateway.error;

import static com.clingrove.gateway.error.ProblemAssert.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.clingrove.gateway.security.TestJwks;
import com.clingrove.platform.error.api.CommonErrorCodes;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** 429 as Problem Details with Retry-After kept (CLG-106). One request per user per second. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "clingrove.rate-limit.user.capacity=1",
        "clingrove.rate-limit.user.refill-per-second=1",
})
class RateLimitProblemDetailsTest {

    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> res.header("Content-Type", "application/json").sendString(Mono.just("{}")))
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

    @Value("${local.server.port}")
    int serverPort;

    @ParameterizedTest
    @ValueSource(strings = {"en", "ar"})
    void overLimitIsProblemDetailsWithRetryAfter(String lang) {
        WebTestClient client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build();
        String token = TestJwks.token(c -> c.subject("limited-" + lang));

        EntityExchangeResult<byte[]> last = null;
        for (int i = 0; i < 3; i++) {
            last = client.get().uri("/api/v1/echo/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header(HttpHeaders.ACCEPT_LANGUAGE, lang)
                    .exchange().expectBody().returnResult();
        }

        assertProblem(last, 429, CommonErrorCodes.RATE_LIMITED, lang);
        assertThat(last.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
    }
}
