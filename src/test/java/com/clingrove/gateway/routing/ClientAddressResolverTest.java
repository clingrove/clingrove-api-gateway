package com.clingrove.gateway.routing;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

/** Every rule of the client address resolver (CLG-256). */
class ClientAddressResolverTest {

    private static final ClientAddressResolver resolver = new ClientAddressResolver(List.of(
            CidrMatcher.parse("10.0.0.0/8"), CidrMatcher.parse("fd00::/8")));

    private static ClientAddress resolve(String connection, String... forwardedFor) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(ip(connection), 40000));
        if (forwardedFor.length > 0) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        return resolver.resolve(request.build());
    }

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static void assertVisitor(ClientAddress address, String expected) {
        assertThat(address.forwardedForInvalid()).isFalse();
        assertThat(address.visitor()).contains(ip(expected));
        assertThat(address.visitorOrConnection()).contains(ip(expected));
    }

    private static void assertInvalid(ClientAddress address, String connection) {
        assertThat(address.forwardedForInvalid()).isTrue();
        assertThat(address.visitor()).as("allow-list refuses").isEmpty();
        assertThat(address.visitorOrConnection()).as("rate limits use the connection").contains(ip(connection));
    }

    @Test
    void untrustedConnectionIgnoresForwardedFor() {
        assertVisitor(resolve("203.0.113.5", "198.51.100.1"), "203.0.113.5");
        assertVisitor(resolve("203.0.113.5", "not-an-ip"), "203.0.113.5");
        assertVisitor(resolve("2001:db8::5", "198.51.100.1"), "2001:db8::5");
    }

    @Test
    void trustedConnectionUsesRightMostUntrustedEntry() {
        assertVisitor(resolve("10.0.0.1", "198.51.100.1"), "198.51.100.1");
        assertVisitor(resolve("10.0.0.1", "203.0.113.66, 198.51.100.1, 10.1.2.3"), "198.51.100.1");
        assertVisitor(resolve("10.0.0.1", " 198.51.100.1 ,10.9.9.9 "), "198.51.100.1");
    }

    @Test
    void severalHeaderLinesAreOneList() {
        assertVisitor(resolve("10.0.0.1", "203.0.113.66, 198.51.100.1", "10.2.2.2"), "198.51.100.1");
        assertVisitor(resolve("10.0.0.1", "198.51.100.1", "10.2.2.2, 10.3.3.3"), "198.51.100.1");
        assertVisitor(resolve("10.0.0.1", "198.51.100.1", "203.0.113.9"), "203.0.113.9");
    }

    @Test
    void missingOrEmptyHeaderGivesConnection() {
        assertVisitor(resolve("10.0.0.1"), "10.0.0.1");
        assertVisitor(resolve("10.0.0.1", ""), "10.0.0.1");
        assertVisitor(resolve("10.0.0.1", " , "), "10.0.0.1");
    }

    @Test
    void onlyTrustedEntriesGiveConnection() {
        assertVisitor(resolve("10.0.0.1", "10.1.1.1, 10.2.2.2"), "10.0.0.1");
        assertVisitor(resolve("fd00::1", "fd00::2"), "fd00::1");
    }

    @Test
    void invalidEntryIsReportedAndRateLimitsFallBackToConnection() {
        for (String bad : List.of("not-an-ip", "unknown", "198.51.100.1:4711", "300.1.1.1", "010.1.1.1", "1.2.3",
                "_hidden", "2001:db8::zz", "198.51.100.1 203.0.113.1")) {
            ClientAddress address = resolve("10.0.0.1", bad);
            assertThat(address.forwardedForInvalid()).as(bad).isTrue();
            assertInvalid(address, "10.0.0.1");
        }
        // Right of the visitor: the chain is broken, nothing in it is believed.
        assertInvalid(resolve("10.0.0.1", "198.51.100.1, garbage"), "10.0.0.1");
        // Spring's list parsing removes quotes around a value (as before for the allow-list).
        assertVisitor(resolve("10.0.0.1", "\"198.51.100.1\""), "198.51.100.1");
        // Left of the visitor: never read, the visitor stands.
        assertVisitor(resolve("10.0.0.1", "garbage, 198.51.100.1"), "198.51.100.1");
    }

    @Test
    void hostNamesAreNeverLookedUp() {
        // A host name is not a literal: invalid, not resolved (localhost would resolve to 127.0.0.1).
        assertInvalid(resolve("10.0.0.1", "localhost"), "10.0.0.1");
        assertInvalid(resolve("10.0.0.1", "example.com"), "10.0.0.1");
    }

    @Test
    void ipv6IsSupported() {
        assertVisitor(resolve("fd00::1", "2001:db8::1"), "2001:db8::1");
        assertVisitor(resolve("fd00::1", "[2001:db8::2]"), "2001:db8::2");
        assertVisitor(resolve("10.0.0.1", "2001:db8::3, fd00::9"), "2001:db8::3");
        assertVisitor(resolve("fd00::1", "198.51.100.1"), "198.51.100.1");
        assertVisitor(resolve("10.0.0.1", "::ffff:198.51.100.7"), "198.51.100.7");
    }

    @Test
    void noConnectionAddressIsUnknown() {
        ClientAddress address = resolver.resolve(MockServerHttpRequest.get("/")
                .header("X-Forwarded-For", "198.51.100.1").build());
        assertThat(address.visitor()).isEmpty();
        assertThat(address.visitorOrConnection()).isEqualTo(Optional.empty());
        assertThat(Arrays.asList(address.connection())).containsOnlyNulls();
    }

    @Test
    void noTrustedProxiesMeansHeaderIsNeverRead() {
        ClientAddressResolver none = new ClientAddressResolver(List.of());
        ClientAddress address = none.resolve(MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(ip("10.0.0.1"), 1))
                .header("X-Forwarded-For", "198.51.100.1").build());
        assertVisitor(address, "10.0.0.1");
    }
}
