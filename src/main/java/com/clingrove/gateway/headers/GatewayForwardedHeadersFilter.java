package com.clingrove.gateway.headers;

import java.net.InetSocketAddress;
import java.net.URI;

import org.springframework.cloud.gateway.filter.headers.HttpHeadersFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

/**
 * Sets X-Forwarded-For/Host/Proto/Port on the downstream request from the real client
 * connection (CLG-103, A4).
 *
 * <p>The built-in Gateway 5 forwarded filters are only active when
 * {@code spring.cloud.gateway.server.webflux.trusted-proxies} is set (spike Q2); none are
 * configured, so the gateway writes these headers itself. Client values are removed earlier by
 * {@link ClientHeaderStripFilter}. Runs last so the built-in remove filters cannot drop them.
 */
@Component
public class GatewayForwardedHeadersFilter implements HttpHeadersFilter, Ordered {

    @Override
    public HttpHeaders filter(HttpHeaders input, ServerWebExchange exchange) {
        ServerHttpRequest request = exchange.getRequest();
        URI uri = request.getURI();
        String scheme = uri.getScheme() != null ? uri.getScheme() : "http";
        int port = uri.getPort() != -1 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
        String host = request.getHeaders().getFirst(HttpHeaders.HOST);
        if (host == null) {
            host = uri.getHost() + (uri.getPort() != -1 ? ":" + uri.getPort() : "");
        }

        HttpHeaders out = new HttpHeaders();
        out.addAll(input);
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote != null) {
            out.set("X-Forwarded-For", remote.getAddress() != null
                    ? remote.getAddress().getHostAddress() : remote.getHostString());
        } else {
            out.remove("X-Forwarded-For");
        }
        out.set("X-Forwarded-Host", host);
        out.set("X-Forwarded-Proto", scheme);
        out.set("X-Forwarded-Port", String.valueOf(port));
        out.remove("Forwarded");
        return out;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
