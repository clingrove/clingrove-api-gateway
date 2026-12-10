package com.clingrove.gateway.routing;

import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Host-based routing (CLG-125; LLD-TA-01 §10.1), bound from {@code clingrove.gateway.hosts} and
 * {@code clingrove.gateway.platform}. Checked at startup: a missing host or a bad CIDR fails the
 * context with a message naming the property.
 */
@ConfigurationProperties("clingrove.gateway")
public record HostRoutingProperties(Hosts hosts, Platform platform) {

    public HostRoutingProperties {
        if (hosts == null) {
            throw new IllegalArgumentException("clingrove.gateway.hosts.app, .platform and .intake must be set");
        }
        platform = platform == null ? new Platform(null, null) : platform;
    }

    /** Host names (no port) of the clinic app, the platform app and public patient intake (CLG-175). */
    public record Hosts(String app, String platform, String intake) {

        public Hosts {
            app = required(app, "clingrove.gateway.hosts.app");
            platform = required(platform, "clingrove.gateway.hosts.platform");
            intake = required(intake, "clingrove.gateway.hosts.intake");
            if (app.equals(platform) || app.equals(intake) || platform.equals(intake)) {
                throw new IllegalArgumentException(
                        "clingrove.gateway.hosts.app, .platform and .intake must differ");
            }
        }

        private static String required(String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(name + " must be set");
            }
            return value.trim().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Who may reach the platform host: client IPs in {@code allowedCidrs} (empty = nobody).
     * {@code trustedProxies}: CIDRs of proxies in front of the gateway whose X-Forwarded-For is
     * believed (empty = none; the TCP peer address is the client).
     */
    public record Platform(List<String> allowedCidrs, List<String> trustedProxies) {

        public Platform {
            allowedCidrs = allowedCidrs == null ? List.of() : List.copyOf(allowedCidrs);
            trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
        }

        List<CidrMatcher> allowedMatchers() {
            return parse(allowedCidrs, "clingrove.gateway.platform.allowed-cidrs");
        }

        List<CidrMatcher> trustedProxyMatchers() {
            return parse(trustedProxies, "clingrove.gateway.platform.trusted-proxies");
        }

        private static List<CidrMatcher> parse(List<String> values, String name) {
            return values.stream()
                    .filter(v -> v != null && !v.isBlank())
                    .map(v -> {
                        try {
                            return CidrMatcher.parse(v);
                        } catch (IllegalArgumentException e) {
                            throw new IllegalArgumentException("Invalid " + name + ": " + e.getMessage(), e);
                        }
                    })
                    .toList();
        }
    }
}
