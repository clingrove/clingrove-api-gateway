package com.clingrove.gateway.routing;

import static com.clingrove.gateway.routing.HostRouteStubs.APP;
import static com.clingrove.gateway.routing.HostRouteStubs.INTAKE;
import static com.clingrove.gateway.routing.HostRouteStubs.anonymous;
import static com.clingrove.gateway.routing.HostRouteStubs.getVia;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Anonymous (app host) and intake rate limits per real visitor behind a trusted proxy (CLG-256).
 * The test client connects from 127.0.0.1. Capacities are the application.yml values (anonymous
 * 20, intake 10); refill is slowed down so the bursts are not timing-sensitive. Each test uses its
 * own addresses, so the buckets of one context do not mix.
 */
class ClientIpRateLimitTest {

    private static final HostRouteStubs stubs = new HostRouteStubs();

    private static final String APP_PATH = "/";
    private static final String INTAKE_PATH = "/api/v1/public/intake/x";
    private static final int APP_BURST = 26;      // anonymous capacity 20
    private static final int INTAKE_BURST = 15;   // intake capacity 10

    @AfterAll
    static void stop() {
        stubs.stop();
    }

    static void register(DynamicPropertyRegistry registry) {
        stubs.register(registry);
        registry.add("clingrove.rate-limit.anonymous.refill-per-second", () -> "1");
        registry.add("clingrove.rate-limit.intake.refill-per-second", () -> "1");
    }

    /** Status codes of {@code count} anonymous GETs, X-Forwarded-For per request (null = none). */
    static List<Integer> burst(int port, String host, String path, int count, IntFunction<String> forwardedFor) {
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            statuses.add(getVia(port, host, path, forwardedFor.apply(i), anonymous())
                    .expectBody().returnResult().getStatus().value());
        }
        return statuses;
    }

    static long count(List<Integer> statuses, int status) {
        return statuses.stream().filter(s -> s == status).count();
    }

    static void assertLimited(List<Integer> statuses, int capacity) {
        assertThat(statuses).allMatch(s -> s == 200 || s == 429);
        assertThat(count(statuses, 200)).as("about the capacity passes").isBetween((long) capacity, capacity + 2L);
        assertThat(count(statuses, 429)).as("the rest is limited").isPositive();
    }

    /** 127.0.0.1 is a trusted proxy. */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "clingrove.gateway.platform.trusted-proxies=127.0.0.1/32"})
    class BehindTrustedProxy {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @Test
        void twoVisitorsHaveSeparateLimitsOnTheAppHost() {
            assertLimited(burst(port, APP, APP_PATH, APP_BURST, i -> "198.51.100.10"), 20);
            assertThat(burst(port, APP, APP_PATH, 15, i -> "198.51.100.11"))
                    .as("visitor B is not affected by visitor A").containsOnly(200);
        }

        @Test
        void twoVisitorsHaveSeparateLimitsOnTheIntakeHost() {
            assertLimited(burst(port, INTAKE, INTAKE_PATH, INTAKE_BURST, i -> "198.51.100.20"), 10);
            assertThat(burst(port, INTAKE, INTAKE_PATH, 9, i -> "198.51.100.21"))
                    .as("visitor B is not affected by visitor A").containsOnly(200);
        }

        @Test
        void inventedEntriesLeftOfTheListDoNotGetPastTheLimit() {
            // The client writes a new address each time; the proxy appends the real one.
            assertLimited(burst(port, APP, APP_PATH, APP_BURST, i -> "203.0.113." + i + ", 198.51.100.30"), 20);
            assertLimited(burst(port, INTAKE, INTAKE_PATH, INTAKE_BURST,
                    i -> "203.0.113." + i + ", 198.51.100.31"), 10);
        }

        @Test
        void invalidEntryIsCountedUnderTheConnectionAddressOnTheAppHost() {
            // 13 invalid + 13 without header: below 20 each, over 20 only if both share 127.0.0.1.
            List<Integer> statuses = burst(port, APP, APP_PATH, APP_BURST, i -> i % 2 == 0 ? "not-an-ip" : null);
            assertLimited(statuses, 20);
        }

        @Test
        void invalidEntryIsCountedUnderTheConnectionAddressOnTheIntakeHost() {
            // 8 invalid + 8 without header: below 10 each, over 10 only if both share 127.0.0.1.
            List<Integer> statuses = burst(port, INTAKE, INTAKE_PATH, 16, i -> i % 2 == 0 ? "localhost" : null);
            assertLimited(statuses, 10);
        }
    }

    /** No trusted proxy: X-Forwarded-For from the client is ignored. */
    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
            "management.server.port=0",
            "clingrove.gateway.platform.trusted-proxies="})
    class NoTrustedProxy {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            register(registry);
        }

        @Value("${local.server.port}")
        int port;

        @Test
        void inventedHeaderFromUntrustedAddressDoesNotGetPastTheAppLimit() {
            assertLimited(burst(port, APP, APP_PATH, APP_BURST, i -> "198.51.100." + i), 20);
        }

        @Test
        void inventedHeaderFromUntrustedAddressDoesNotGetPastTheIntakeLimit() {
            assertLimited(burst(port, INTAKE, INTAKE_PATH, INTAKE_BURST, i -> "198.51.100." + i), 10);
        }
    }
}
