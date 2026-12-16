package com.clingrove.gateway.headers;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

import org.springframework.http.HttpHeaders;
import org.springframework.security.web.server.header.ServerHttpHeadersWriter;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import reactor.core.publisher.Mono;

/**
 * Security response headers on every gateway response, including 401/403 (CLG-103, A4).
 * Values are set, not added, so a downstream cannot weaken them.
 *
 * <p>The CSP is built once at startup (CLG-144): only the Keycloak origin
 * ({@code clingrove.gateway.csp.auth-origin}) is allowed, and only for connect-src (OIDC
 * discovery/token) and frame-src (silent-refresh iframe). img-src also allows data: images: the
 * clinic app draws its QR codes (ID scan pairing, check-in sheet) as data URLs. It also allows blob:
 * images, for the photo previews of the phone ID scan page (in-memory object URLs). Created as one
 * bean by {@link GatewayHeadersConfig}.
 */
public final class GatewayResponseHeadersWriter implements ServerHttpHeadersWriter {

    public static final String AUTH_ORIGIN_PROPERTY = "clingrove.gateway.csp.auth-origin";
    public static final String HSTS = "max-age=31536000; includeSubDomains";

    private static final PathPattern API = PathPatternParser.defaultInstance.parse("/api/**");

    private final boolean hstsEnabled;
    private final String csp;

    /** @throws IllegalArgumentException if {@code authOrigin} is not scheme://host[:port] */
    public GatewayResponseHeadersWriter(boolean hstsEnabled, String authOrigin) {
        this.hstsEnabled = hstsEnabled;
        this.csp = csp(authOrigin);
    }

    /** The Content-Security-Policy value for the given auth origin. */
    public static String csp(String authOrigin) {
        String origin = requireOrigin(authOrigin);
        return "default-src 'self'; img-src 'self' data: blob:; connect-src 'self' " + origin + "; frame-src 'self' " + origin
                + "; frame-ancestors 'none'; object-src 'none'; base-uri 'self'";
    }

    public String csp() {
        return csp;
    }

    /** Accepts only an origin: http(s)://host[:port], nothing else (no path, query or user). */
    static String requireOrigin(String value) {
        if (value == null || value.isBlank()) {
            throw invalid(value, "missing");
        }
        URI uri;
        try {
            uri = new URI(value.trim());
        } catch (URISyntaxException e) {
            throw invalid(value, "not a URI");
        }
        String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw invalid(value, "scheme must be http or https");
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null) {
            throw invalid(value, "must be scheme://host[:port]");
        }
        if (!uri.getRawPath().isEmpty() || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalid(value, "no path, query or fragment allowed");
        }
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    private static IllegalArgumentException invalid(String value, String reason) {
        return new IllegalArgumentException(
                AUTH_ORIGIN_PROPERTY + " is not a valid origin (" + reason + "): '" + value + "'");
    }

    @Override
    public Mono<Void> writeHttpHeaders(ServerWebExchange exchange) {
        HttpHeaders headers = exchange.getResponse().getHeaders();
        headers.set("Content-Security-Policy", csp);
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
