package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.APP;
import static com.clingrove.gateway.routing.HostRouteStubs.PLATFORM;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import com.clingrove.gateway.security.TestJwks;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Desk side of the ID scan (CLG-207): route {@code app-scan-sessions} and the two RECEPTIONIST
 * rules, next to the phone's public upload route. Rate limits are raised so they never interfere.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "clingrove.rate-limit.user.capacity=10000",
        "clingrove.rate-limit.anonymous.capacity=10000",
        "clingrove.rate-limit.intake.capacity=10000"})
class ScanSessionRoutesTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();
    private static final String SESSIONS = "/api/v1/scan-sessions";
    private static final String SESSION = SESSIONS + "/3f2b8c1e-7d4a-4e9b-9c55-0a1b2c3d4e5f";
    private static final String UPLOAD = SESSION + "/upload";
    private static final String[] NO_TOKEN = null;

    static {
        stubs.patient.stubFor(post(urlEqualTo(SESSIONS)).willReturn(aResponse()
                .withStatus(201)
                .withHeader("Content-Type", "text/plain")
                .withBody("patient")));
    }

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

    @BeforeEach
    void reset() {
        stubs.reset();
    }

    private WebTestClient.ResponseSpec call(HttpMethod method, String host, String path, byte[] body,
            String... roles) {
        WebTestClient.RequestBodySpec spec = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port).build()
                .method(method).uri(path)
                .header(HttpHeaders.HOST, host + ":" + port);
        if (roles != null) {
            spec = spec.header(HttpHeaders.AUTHORIZATION,
                    "Bearer " + TestJwks.token(c -> c.claim("roles", List.of(roles))));
        }
        if (body != null) {
            return spec.contentType(MediaType.APPLICATION_OCTET_STREAM).bodyValue(body).exchange();
        }
        return spec.exchange();
    }

    // --- desk side on the app host ---

    @Test
    void receptionistCreatesSessionRoutedToPatient() {
        call(HttpMethod.POST, APP, SESSIONS, null, "RECEPTIONIST")
                .expectStatus().isCreated()
                .expectBody(String.class).isEqualTo("patient");
        stubs.patient.verify(1, postRequestedFor(urlEqualTo(SESSIONS))
                .withHeader("Authorization", matching("Bearer .+")));
    }

    @Test
    void receptionistPollsSessionRoutedToPatient() {
        call(HttpMethod.GET, APP, SESSION, null, "RECEPTIONIST")
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("patient");
        stubs.patient.verify(1, getRequestedFor(urlEqualTo(SESSION))
                .withHeader("Authorization", matching("Bearer .+")));
    }

    static Stream<Arguments> forbidden() {
        return Stream.of(
                Arguments.of("POST", SESSIONS, "DOCTOR"),
                Arguments.of("POST", SESSIONS, "ORG_ADMIN"),
                Arguments.of("GET", SESSION, "DOCTOR"));
    }

    @ParameterizedTest(name = "{2} {0} {1} -> 403")
    @MethodSource("forbidden")
    void otherRoleIs403(String method, String path, String role) {
        call(HttpMethod.valueOf(method), APP, path, null, role).expectStatus().isForbidden();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    static Stream<Arguments> tokenRequired() {
        return Stream.of(
                Arguments.of("POST", SESSIONS),
                Arguments.of("GET", SESSION));
    }

    @ParameterizedTest(name = "{0} {1} without token -> 401")
    @MethodSource("tokenRequired")
    void noTokenIs401(String method, String path) {
        call(HttpMethod.valueOf(method), APP, path, null, NO_TOKEN).expectStatus().isUnauthorized();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    // --- phone upload stays public, 8 MB ---

    @Test
    void uploadWithoutTokenIsRouted() {
        call(HttpMethod.POST, APP, UPLOAD, new byte[2 * 1024 * 1024], NO_TOKEN)
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("patient");
        stubs.patient.verify(1, postRequestedFor(urlEqualTo(UPLOAD)));
    }

    @Test
    void uploadOverEightMegabytesIs413() {
        call(HttpMethod.POST, APP, UPLOAD, new byte[9 * 1024 * 1024], NO_TOKEN)
                .expectStatus().isEqualTo(413)
                .expectBody().jsonPath("$.code").isEqualTo("common.payload-too-large");
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    // --- platform host: cross-host 404 ---

    static Stream<Arguments> platformPaths() {
        return Stream.of(
                Arguments.of("POST", SESSIONS),
                Arguments.of("GET", SESSION),
                Arguments.of("POST", UPLOAD));
    }

    @ParameterizedTest(name = "platform {0} {1} -> 404")
    @MethodSource("platformPaths")
    void platformHostIs404(String method, String path) {
        byte[] body = "POST".equals(method) ? new byte[1] : null;
        call(HttpMethod.valueOf(method), PLATFORM, path, body, "RECEPTIONIST").expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
        call(HttpMethod.valueOf(method), PLATFORM, path, body, NO_TOKEN).expectStatus().isNotFound();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
        stubs.webPlatform.verify(0, anyRequestedFor(anyUrl()));
    }
}
