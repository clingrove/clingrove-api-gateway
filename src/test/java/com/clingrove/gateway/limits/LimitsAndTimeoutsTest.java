package com.clingrove.gateway.limits;

import static com.clingrove.gateway.error.ProblemAssert.assertProblem;

import java.time.Duration;
import java.util.Arrays;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;

import com.clingrove.gateway.security.TestJwks;
import com.clingrove.platform.error.api.CommonErrorCodes;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** Body size limits and upstream timeouts on the configured routes (CLG-107, A8). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class LimitsAndTimeoutsTest {

    private static final int TWO_MB = 2 * 1024 * 1024;

    // Mock downstream: reads the whole body; /api/v1/echo/slow answers after 12 s.
    private static final DisposableServer downstream = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((req, res) -> {
                Mono<String> body = req.receive().aggregate().asString().defaultIfEmpty("")
                        .map(b -> "{\"bytes\":" + b.length() + "}");
                if (req.uri().startsWith("/api/v1/echo/slow")) {
                    body = body.delayElement(Duration.ofSeconds(12));
                }
                return res.header("Content-Type", "application/json").sendString(body);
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

    @Value("${local.server.port}")
    int serverPort;

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + serverPort)
                .responseTimeout(Duration.ofSeconds(30)).build();
    }

    private static byte[] json(int size) {
        byte[] bytes = new byte[size];
        Arrays.fill(bytes, (byte) 'a');
        bytes[0] = '"';
        bytes[size - 1] = '"';
        return bytes;
    }

    @Test
    void twoMegabyteJsonOnDefaultRouteIs413() {
        assertProblem(client().method(HttpMethod.GET).uri("/api/v1/echo/me")
                .headers(h -> h.setBearerAuth(TestJwks.validToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json(TWO_MB))
                .exchange().expectBody().returnResult(), 413, CommonErrorCodes.PAYLOAD_TOO_LARGE, "ar");
    }

    @Test
    void twoMegabyteChunkedJsonOnDefaultRouteIs413() {
        Flux<DataBuffer> chunks = Flux.range(0, 32)
                .map(i -> DefaultDataBufferFactory.sharedInstance.wrap(json(64 * 1024)));
        assertProblem(client().method(HttpMethod.GET).uri("/api/v1/echo/me")
                .headers(h -> h.setBearerAuth(TestJwks.validToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(BodyInserters.fromDataBuffers(chunks))
                .exchange().expectBody().returnResult(), 413, CommonErrorCodes.PAYLOAD_TOO_LARGE, "ar");
    }

    @Test
    void twoMegabyteMultipartOnUploadRouteIs200() {
        MultipartBodyBuilder parts = new MultipartBodyBuilder();
        parts.part("file", new ByteArrayResource(new byte[TWO_MB]) {
            @Override
            public String getFilename() {
                return "scan.bin";
            }
        }).contentType(MediaType.APPLICATION_OCTET_STREAM);

        client().post().uri("/api/v1/echo/upload")
                .headers(h -> h.setBearerAuth(TestJwks.validToken()))
                .body(BodyInserters.fromMultipartData(parts.build()))
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void slowDownstreamOnDefaultRouteIs504() {
        assertProblem(client().get().uri("/api/v1/echo/slow")
                .headers(h -> h.setBearerAuth(TestJwks.validToken()))
                .exchange().expectBody().returnResult(), 504, CommonErrorCodes.SERVICE_UNAVAILABLE, "ar");
    }
}
