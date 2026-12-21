package com.clingrove.gateway.routing;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import org.springframework.http.server.reactive.ServerHttpRequest;

/**
 * Finds the client address of a request (CLG-256), for the platform allow-list and the anonymous
 * and intake rate limits. The trusted proxies are {@code clingrove.gateway.platform.trusted-proxies}
 * ({@code PLATFORM_TRUSTED_PROXIES}).
 *
 * <ul>
 *   <li>Connection address not a trusted proxy: that address; X-Forwarded-For is ignored.</li>
 *   <li>Trusted proxy: X-Forwarded-For is read from right to left (several header lines are one
 *       list) and the first entry that is not a trusted proxy is the visitor. Entries further
 *       left were written by the client and are not believed.</li>
 *   <li>No or empty header, or only trusted proxies in it: the connection address.</li>
 *   <li>An entry that is not an IPv4 or IPv6 literal (host name, port, garbage): reported as
 *       invalid, see {@link ClientAddress}.</li>
 * </ul>
 *
 * <p>Only IP literals are parsed ({@link CidrMatcher#parseLiteral}), so no DNS lookup is done.
 */
public final class ClientAddressResolver {

    static final String X_FORWARDED_FOR = "X-Forwarded-For";

    private final List<CidrMatcher> trustedProxies;

    ClientAddressResolver(List<CidrMatcher> trustedProxies) {
        this.trustedProxies = List.copyOf(trustedProxies);
    }

    public static ClientAddressResolver of(HostRoutingProperties properties) {
        return new ClientAddressResolver(properties.platform().trustedProxyMatchers());
    }

    public ClientAddress resolve(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return ClientAddress.unknown();
        }
        InetAddress connection = remote.getAddress();
        if (!isTrustedProxy(connection)) {
            return ClientAddress.direct(connection);
        }
        List<String> hops = request.getHeaders().getValuesAsList(X_FORWARDED_FOR);
        for (int i = hops.size() - 1; i >= 0; i--) {
            Optional<InetAddress> hop = CidrMatcher.parseLiteral(hops.get(i));
            if (hop.isEmpty()) {
                return ClientAddress.invalid(connection);
            }
            if (!isTrustedProxy(hop.get())) {
                return ClientAddress.forwarded(connection, hop.get());
            }
        }
        return ClientAddress.direct(connection);
    }

    private boolean isTrustedProxy(InetAddress address) {
        return trustedProxies.stream().anyMatch(m -> m.matches(address));
    }
}
