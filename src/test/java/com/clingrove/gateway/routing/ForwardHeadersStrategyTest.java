package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.APP;
import static com.clingrove.gateway.routing.HostRouteStubs.anonymous;
import static com.clingrove.gateway.routing.HostRouteStubs.getVia;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * CLG-256: {@code server.forward-headers-strategy: none} keeps the connection address as it is,
 * also on a cloud platform where Boot would otherwise turn "native" on. The gateway writes the
 * downstream X-Forwarded-For from the connection address, so the back end shows what it was.
 */
class ForwardHeadersStrategyTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();

    @AfterAll
    static void stop() {
        stubs.stop();
    }

    /** As deployed on Kubernetes, with the application.yml strategy. */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "spring.main.cloud-platform=kubernetes"})
    class OnKubernetes {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            stubs.register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @Autowired
        Environment environment;

        @BeforeEach
        void reset() {
            stubs.reset();
        }

        @Test
        void strategyIsNone() {
            assertThat(environment.getProperty("server.forward-headers-strategy")).isEqualTo("none");
        }

        @Test
        void connectionAddressStaysUnchangedWhenForwardedForIsSent() {
            getVia(port, APP, "/fwd-none", "203.0.113.9", anonymous()).expectStatus().isOk();
            stubs.webClinic.verify(getRequestedFor(urlEqualTo("/fwd-none"))
                    .withHeader("X-Forwarded-For", equalTo("127.0.0.1")));
        }
    }

    /** Control: what "native" (Boot's cloud default) would do; proves the test above can fail. */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "server.forward-headers-strategy=native"})
    class NativeControl {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            stubs.register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @BeforeEach
        void reset() {
            stubs.reset();
        }

        @Test
        void nativeWouldTakeTheClientWrittenAddress() {
            getVia(port, APP, "/fwd-native", "203.0.113.9", anonymous()).expectStatus().isOk();
            stubs.webClinic.verify(getRequestedFor(urlEqualTo("/fwd-native"))
                    .withHeader("X-Forwarded-For", equalTo("203.0.113.9")));
        }
    }
}
