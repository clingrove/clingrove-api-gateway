package com.clingrove.dev.echo;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Signs JWTs with a local RSA key and serves the JWK set from a local HTTP server. The issuer
 * (127.0.0.1:8180) is never contacted: keys must come from jwk-set-uri, as in Docker.
 */
@SpringBootTest
@AutoConfigureMockMvc
class EchoControllerTest {

    static final String ISSUER = "http://127.0.0.1:8180/realms/clingrove";
    static final String SERVICE_CLIENT = "test-service";
    static final String ORG = UUID.randomUUID().toString();
    static final String USER = UUID.randomUUID().toString();
    static final String CENTER_A = UUID.randomUUID().toString();
    static final String CENTER_B = UUID.randomUUID().toString();

    static RSAKey key;
    static HttpServer jwks;

    @Autowired
    MockMvc mvc;

    @BeforeAll
    static void startJwks() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("test-key").generate();
        byte[] body = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/certs", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwks.start();
    }

    @AfterAll
    static void stopJwks() {
        jwks.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("clingrove.security.service-clients", () -> SERVICE_CLIENT);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + jwks.getAddress().getPort() + "/certs");
    }

    static String token(String audience, List<String> roles) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(USER)
                .audience(audience)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("org_id", ORG)
                .claim("roles", roles)
                .claim("center_ids", List.of(CENTER_A, CENTER_B))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(),
                claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    void meShowsContextBuiltByLib() throws Exception {
        mvc.perform(get("/api/v1/echo/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("clingrove-api", List.of("DOCTOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextType").value("USER"))
                .andExpect(jsonPath("$.orgId").value(ORG))
                .andExpect(jsonPath("$.userId").value(USER))
                .andExpect(jsonPath("$.roles[0]").value("DOCTOR"))
                .andExpect(jsonPath("$.centerIds.length()").value(2))
                .andExpect(jsonPath("$.allCenters").value(false))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andExpect(jsonPath("$.orgHeaderSeen").value(false))
                .andExpect(jsonPath("$.token").doesNotExist())
                .andExpect(jsonPath("$.authorization").doesNotExist());
    }

    @Test
    void orgHeaderOnUserTokenIsRejectedByLib() throws Exception {
        mvc.perform(get("/api/v1/echo/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("clingrove-api", List.of("DOCTOR")))
                        .header(EchoController.ORG_HEADER, ORG))
                .andExpect(status().isForbidden());
    }

    @Test
    void orgHeaderOnServiceTokenIsReportedButNotEchoed() throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(UUID.randomUUID().toString())
                .audience("clingrove-api")
                .claim("azp", SERVICE_CLIENT)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(),
                claims);
        jwt.sign(new RSASSASigner(key));
        mvc.perform(get("/api/v1/echo/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt.serialize())
                        .header(EchoController.ORG_HEADER, ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextType").value("SERVICE"))
                .andExpect(jsonPath("$.orgId").value(ORG))
                .andExpect(jsonPath("$.orgHeaderSeen").value(true))
                .andExpect(jsonPath("$." + EchoController.ORG_HEADER).doesNotExist());
    }

    @Test
    void noTokenIs401ProblemDetails() throws Exception {
        mvc.perform(get("/api/v1/echo/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void wrongAudienceIs401() throws Exception {
        mvc.perform(get("/api/v1/echo/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("some-other-api", List.of("DOCTOR"))))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void doctorOnlyNeedsDoctorRole() throws Exception {
        mvc.perform(get("/api/v1/echo/doctor-only")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("clingrove-api", List.of("DOCTOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orgId").value(ORG));
        mvc.perform(get("/api/v1/echo/doctor-only")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("clingrove-api", List.of("RECEPTIONIST"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void uploadCountsBytes() throws Exception {
        var file = new MockMultipartFile("file", "a.bin", MediaType.APPLICATION_OCTET_STREAM_VALUE, new byte[1234]);
        mvc.perform(multipart("/api/v1/echo/upload").file(file)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("clingrove-api", List.of("DOCTOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bytes").value(1234));
    }

    @Test
    void slowWaitsAndRejectsOutOfRange() throws Exception {
        String bearer = "Bearer " + token("clingrove-api", List.of("DOCTOR"));
        mvc.perform(get("/api/v1/echo/slow").param("ms", "10").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waitedMs").value(10));
        mvc.perform(get("/api/v1/echo/slow").param("ms", "70001").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest());
    }
}
