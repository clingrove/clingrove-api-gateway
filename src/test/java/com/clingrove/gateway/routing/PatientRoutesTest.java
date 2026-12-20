package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.APP;
import static com.clingrove.gateway.routing.HostRouteStubs.INTAKE;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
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
 * Patient routes, roles and the intake host (CLG-175; LLD-PAT-90 §5, LLD-PAT-02 §4.3-4.4).
 * Rate limits are raised here so they never interfere; the intake limit is tested in
 * {@link IntakeRateLimitTest}.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "clingrove.rate-limit.user.capacity=10000",
        "clingrove.rate-limit.anonymous.capacity=10000",
        "clingrove.rate-limit.intake.capacity=10000"})
class PatientRoutesTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();
    private static final String ORG_ID = "11111111-1111-1111-1111-111111111111";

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
            spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token(roles));
        }
        if (body != null) {
            return spec.contentType(MediaType.APPLICATION_OCTET_STREAM).bodyValue(body).exchange();
        }
        return spec.exchange();
    }

    private static String token(String... roles) {
        return TestJwks.token(c -> c.claim("roles", List.of(roles)));
    }

    private static final String[] NO_TOKEN = null;

    // --- role matrix on the app host ---

    static Stream<Arguments> allowed() {
        return Stream.of(
                Arguments.of("POST", "/api/v1/patients/42/reactivate", "RECEPTIONIST"),
                Arguments.of("POST", "/api/v1/patients/42/reactivate", "ORG_ADMIN"),
                Arguments.of("GET", "/api/v1/patients", "RECEPTIONIST"),
                Arguments.of("POST", "/api/v1/patients", "RECEPTIONIST"),
                Arguments.of("PUT", "/api/v1/patients/42", "RECEPTIONIST"),
                Arguments.of("PATCH", "/api/v1/patients/42", "RECEPTIONIST"),
                Arguments.of("DELETE", "/api/v1/patients/42", "RECEPTIONIST"),
                Arguments.of("GET", "/api/v1/patients/42", "DOCTOR"),
                Arguments.of("GET", "/api/v1/patients", "DOCTOR"),
                Arguments.of("POST", "/api/v1/patients/search", "RECEPTIONIST"),
                Arguments.of("POST", "/api/v1/patients/search", "DOCTOR"),
                Arguments.of("GET", "/api/v1/admin/patient-settings", "ORG_ADMIN"),
                Arguments.of("PUT", "/api/v1/admin/patient-settings/fields", "ORG_ADMIN"));
    }

    @ParameterizedTest(name = "{2} {0} {1} -> patient")
    @MethodSource("allowed")
    void allowedRoleIsRoutedToPatient(String method, String path, String role) {
        call(HttpMethod.valueOf(method), APP, path, null, role)
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("patient");
        stubs.patient.verify(1, anyRequestedFor(urlEqualTo(path))
                .withHeader("Authorization", matching("Bearer .+")));
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
    }

    static Stream<Arguments> forbidden() {
        return Stream.of(
                Arguments.of("POST", "/api/v1/patients/42/reactivate", "DOCTOR"),
                Arguments.of("POST", "/api/v1/patients/42/reactivate", "NURSE"),
                Arguments.of("POST", "/api/v1/patients", "DOCTOR"),
                Arguments.of("POST", "/api/v1/patients/provisional", "DOCTOR"),
                Arguments.of("POST", "/api/v1/patients/search/x", "DOCTOR"),
                Arguments.of("PUT", "/api/v1/patients/search", "DOCTOR"),
                Arguments.of("POST", "/api/v1/patients/search", "NURSE"),
                Arguments.of("POST", "/api/v1/patients/search", "ORG_ADMIN"),
                Arguments.of("PUT", "/api/v1/patients/42", "DOCTOR"),
                Arguments.of("DELETE", "/api/v1/patients/42", "DOCTOR"),
                Arguments.of("GET", "/api/v1/patients/42", "NURSE"),
                Arguments.of("GET", "/api/v1/patients/42", "ORG_ADMIN"),
                Arguments.of("POST", "/api/v1/patients", "ORG_ADMIN"),
                Arguments.of("GET", "/api/v1/admin/patient-settings", "RECEPTIONIST"),
                Arguments.of("GET", "/api/v1/admin/patient-settings", "DOCTOR"));
    }

    @ParameterizedTest(name = "{2} {0} {1} -> 403")
    @MethodSource("forbidden")
    void otherRoleIs403(String method, String path, String role) {
        call(HttpMethod.valueOf(method), APP, path, null, role).expectStatus().isForbidden();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    static Stream<Arguments> tokenRequired() {
        return Stream.of(
                Arguments.of("POST", "/api/v1/patients/42/reactivate"),
                Arguments.of("GET", "/api/v1/patients"),
                Arguments.of("POST", "/api/v1/patients"),
                Arguments.of("GET", "/api/v1/admin/patient-settings"));
    }

    @ParameterizedTest(name = "{0} {1} without token -> 401")
    @MethodSource("tokenRequired")
    void noTokenIs401(String method, String path) {
        call(HttpMethod.valueOf(method), APP, path, null, NO_TOKEN).expectStatus().isUnauthorized();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    // --- scan upload (no token at the gateway, 8 MB) ---

    @Test
    void scanUploadWithoutTokenIsRouted() {
        call(HttpMethod.POST, APP, "/api/v1/scan-sessions/s1/upload", new byte[2 * 1024 * 1024], NO_TOKEN)
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("patient");
        stubs.patient.verify(1, postRequestedFor(urlEqualTo("/api/v1/scan-sessions/s1/upload")));
    }

    @Test
    void scanUploadWithPairingTokenRelaysItUnchecked() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .post().uri("/api/v1/scan-sessions/s1/upload")
                .header(HttpHeaders.HOST, APP + ":" + port)
                .header(HttpHeaders.AUTHORIZATION, "Bearer pairing-token-not-a-jwt")
                .bodyValue("x")
                .exchange()
                .expectStatus().isOk();
        stubs.patient.verify(1, postRequestedFor(urlEqualTo("/api/v1/scan-sessions/s1/upload"))
                .withHeader("Authorization", matching("Bearer pairing-token-not-a-jwt")));
    }

    @Test
    void scanUploadOverEightMegabytesIs413() {
        call(HttpMethod.POST, APP, "/api/v1/scan-sessions/s1/upload", new byte[9 * 1024 * 1024], NO_TOKEN)
                .expectStatus().isEqualTo(413)
                .expectBody().jsonPath("$.code").isEqualTo("common.payload-too-large");
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void otherScanSessionPathsNeedAToken() {
        call(HttpMethod.GET, APP, "/api/v1/scan-sessions/s1/upload", null, NO_TOKEN).expectStatus().isUnauthorized();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    // --- intake host ---

    @Test
    void intakeIsRoutedWithoutTokenAndStripsAuthAndOrgHeaders() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .post().uri("/api/v1/public/intake/x")
                .header(HttpHeaders.HOST, INTAKE + ":" + port)
                .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token")
                .header("X-Clingrove-Org-Id", ORG_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"name\":\"a\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("patient");
        stubs.patient.verify(1, postRequestedFor(urlEqualTo("/api/v1/public/intake/x"))
                .withHeader("Authorization", absent())
                .withHeader("X-Clingrove-Org-Id", absent()));
    }

    @Test
    void intakeWithValidTokenStillReachesPatientWithoutIt() {
        call(HttpMethod.GET, INTAKE, "/api/v1/public/intake/x", null, "RECEPTIONIST").expectStatus().isOk();
        stubs.patient.verify(1, anyRequestedFor(urlEqualTo("/api/v1/public/intake/x"))
                .withHeader("Authorization", absent()));
    }

    @Test
    void otherApiPathsOnIntakeHostAre404() {
        call(HttpMethod.GET, INTAKE, "/api/v1/patients", null, "RECEPTIONIST").expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
        call(HttpMethod.GET, INTAKE, "/api/v1/patients", null, NO_TOKEN).expectStatus().isNotFound();
        call(HttpMethod.GET, INTAKE, "/api", null, NO_TOKEN).expectStatus().isNotFound();
        call(HttpMethod.HEAD, INTAKE, "/api/v1/admin/centers", null, NO_TOKEN).expectStatus().isNotFound();
        call(HttpMethod.POST, INTAKE, "/api/v1/scan-sessions/s1/upload", new byte[1], NO_TOKEN)
                .expectStatus().isNotFound();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
        stubs.tenantAdmin.verify(0, anyRequestedFor(anyUrl()));
        stubs.webClinic.verify(0, anyRequestedFor(anyUrl()));
        stubs.webIntake.verify(0, anyRequestedFor(anyUrl()));
    }

    // --- intake web app (CLG-247) ---

    @Test
    void intakeWebIsServedByWebIntakeWithoutAuthAndStripsHeaders() {
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .get().uri("/i/abc123")
                .header(HttpHeaders.HOST, INTAKE + ":" + port)
                .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token")
                .header("X-Clingrove-Org-Id", ORG_ID)
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("web-intake");
        stubs.webIntake.verify(1, getRequestedFor(urlEqualTo("/i/abc123"))
                .withHeader("Authorization", absent())
                .withHeader("X-Clingrove-Org-Id", absent()));
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
        stubs.webClinic.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void intakeWebRootAndHeadWithAndWithoutPort() {
        call(HttpMethod.GET, INTAKE, "/", null, NO_TOKEN).expectStatus().isOk()
                .expectBody(String.class).isEqualTo("web-intake");
        call(HttpMethod.HEAD, INTAKE, "/assets/app.js", null, NO_TOKEN).expectStatus().isOk();
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .get().uri("/")
                .header(HttpHeaders.HOST, INTAKE)
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("web-intake");
        stubs.webIntake.verify(3, anyRequestedFor(anyUrl()));
    }

    @Test
    void otherMethodsOnIntakeWebAre404() {
        call(HttpMethod.POST, INTAKE, "/", new byte[1], NO_TOKEN).expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
        call(HttpMethod.PUT, INTAKE, "/i/abc123", new byte[1], NO_TOKEN).expectStatus().isNotFound();
        call(HttpMethod.DELETE, INTAKE, "/i/abc123", null, NO_TOKEN).expectStatus().isNotFound();
        stubs.webIntake.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void intakeBodyOver64KilobytesIs413() {
        call(HttpMethod.POST, INTAKE, "/api/v1/public/intake/x", new byte[65 * 1024], NO_TOKEN)
                .expectStatus().isEqualTo(413)
                .expectBody().jsonPath("$.code").isEqualTo("common.payload-too-large");
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void intakePathOnAppHostIs404() {
        call(HttpMethod.GET, APP, "/api/v1/public/intake/x", null, NO_TOKEN).expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("common.not-found");
        call(HttpMethod.GET, APP, "/api/v1/public/intake/x", null, "RECEPTIONIST").expectStatus().isNotFound();
        stubs.patient.verify(0, anyRequestedFor(anyUrl()));
        stubs.webClinic.verify(0, anyRequestedFor(anyUrl()));
    }
}
