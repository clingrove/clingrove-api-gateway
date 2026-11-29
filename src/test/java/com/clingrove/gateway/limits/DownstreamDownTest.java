package com.clingrove.gateway.limits;

import static com.clingrove.gateway.error.ProblemAssert.assertProblem;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.clingrove.gateway.security.TestJwks;
import com.clingrove.platform.error.api.CommonErrorCodes;

/** A default route whose service cannot be reached answers 503 (CLG-107, A8). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "ECHO_STUB_URI=http://127.0.0.1:1",   // nothing listens on port 1
})
class DownstreamDownTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        TestJwks.register(registry);
    }

    @Value("${local.server.port}")
    int serverPort;

    @Test
    void downstreamDownIs503() {
        assertProblem(WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort).build()
                .get().uri("/api/v1/echo/me")
                .headers(h -> h.setBearerAuth(TestJwks.validToken()))
                .exchange().expectBody().returnResult(), 503, CommonErrorCodes.SERVICE_UNAVAILABLE, "ar");
    }
}
