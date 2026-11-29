package com.clingrove.gateway.headers;

import org.springframework.http.HttpHeaders;
import org.springframework.security.web.server.header.ServerHttpHeadersWriter;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import reactor.core.publisher.Mono;

/**
 * Security response headers on every gateway response, including 401/403 (CLG-103, A4).
 * Values are set, not added, so a downstream cannot weaken them.
 */
public final class GatewayResponseHeadersWriter implements ServerHttpHeadersWriter {

    public static final String CSP =
            "default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'";
    public static final String HSTS = "max-age=31536000; includeSubDomains";

    private static final PathPattern API = PathPatternParser.defaultInstance.parse("/api/**");

    private final boolean hstsEnabled;

    public GatewayResponseHeadersWriter(boolean hstsEnabled) {
        this.hstsEnabled = hstsEnabled;
    }

    @Override
    public Mono<Void> writeHttpHeaders(ServerWebExchange exchange) {
        HttpHeaders headers = exchange.getResponse().getHeaders();
        headers.set("Content-Security-Policy", CSP);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "no-referrer");
        if (API.matches(exchange.getRequest().getPath().pathWithinApplication())) {
            headers.set(HttpHeaders.CACHE_CONTROL, "no-store");
        }
        if (hstsEnabled) {
            // Set on every response: TLS ends before the gateway, so the request is never "secure".
            headers.set("Strict-Transport-Security", HSTS);
        }
        return Mono.empty();
    }
}
