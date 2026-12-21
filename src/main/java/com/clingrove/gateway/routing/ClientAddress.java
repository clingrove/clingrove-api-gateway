package com.clingrove.gateway.routing;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Optional;
import org.springframework.web.server.ServerWebExchange;

/**
 * The client address of one request (CLG-256), as found by {@link ClientAddressResolver} and
 * stored on the exchange by {@link ClientAddressFilter}. Each caller chooses what to do when the
 * X-Forwarded-For chain from a trusted proxy holds an invalid entry:
 *
 * <ul>
 *   <li>platform allow-list: {@link #visitor()}, empty, so the request is refused;</li>
 *   <li>rate limits: {@link #visitorOrConnection()}, the connection address.</li>
 * </ul>
 *
 * @param connection the TCP peer address; null when the connection has none
 * @param resolved the visitor's address; null when unknown or the chain is invalid
 * @param forwardedForInvalid a trusted proxy sent an X-Forwarded-For entry that is not an IP
 */
public record ClientAddress(InetAddress connection, InetAddress resolved, boolean forwardedForInvalid) {

    /** Exchange attribute holding the request's ClientAddress. */
    public static final String ATTRIBUTE = ClientAddress.class.getName();

    static ClientAddress unknown() {
        return new ClientAddress(null, null, false);
    }

    static ClientAddress direct(InetAddress connection) {
        return new ClientAddress(connection, connection, false);
    }

    static ClientAddress forwarded(InetAddress connection, InetAddress visitor) {
        return new ClientAddress(connection, visitor, false);
    }

    static ClientAddress invalid(InetAddress connection) {
        return new ClientAddress(connection, null, true);
    }

    /** The visitor; empty when there is no address or the forwarded chain is invalid. */
    public Optional<InetAddress> visitor() {
        return Optional.ofNullable(resolved);
    }

    /** The visitor, or the connection address when the forwarded chain is invalid. */
    public Optional<InetAddress> visitorOrConnection() {
        return Optional.ofNullable(resolved != null ? resolved : connection);
    }

    /**
     * The address stored by {@link ClientAddressFilter}. Without one (the filter did not run),
     * only the connection address, never a header.
     */
    public static ClientAddress of(ServerWebExchange exchange) {
        ClientAddress stored = exchange.getAttribute(ATTRIBUTE);
        if (stored != null) {
            return stored;
        }
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        return remote == null || remote.getAddress() == null ? unknown() : direct(remote.getAddress());
    }
}
