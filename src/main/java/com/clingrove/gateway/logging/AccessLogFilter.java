package com.clingrove.gateway.logging;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import com.clingrove.gateway.error.GatewayErrorWebExceptionHandler;
import com.clingrove.platform.core.correlation.CorrelationId;
import com.clingrove.platform.core.logging.LogFields;

import reactor.core.publisher.Mono;

/**
 * One access line per request (CLG-105, A7) on logger {@code clingrove.access} at INFO.
 *
 * <p>Fields: {@code method}, {@code path} (the path only, never the query string), {@code status},
 * {@code durationMs}, {@code routeId}, and the platform fields {@code userId} (JWT {@code sub}),
 * {@code orgId} (JWT {@code org_id}) and {@code correlationId}, which platform-core writes from
 * the MDC. Never bodies, query string, Authorization, cookies or other headers.
 *
 * <p>Runs right inside {@link CorrelationIdFilter}, outside Spring Security, so rejected requests
 * are logged too. The security context is not visible out here, so {@link #principalCapture()}
 * (added to the security chain) copies {@code sub} and {@code org_id} into exchange attributes.
 * Reactor Netty's own access log stays off ({@link NettyAccessLogConfig}).
 */
@Component
public class AccessLogFilter implements WebFilter, Ordered {

    public static final String LOGGER = "clingrove.access";
    public static final int ORDER = CorrelationIdFilter.ORDER + 1;

    static final String USER_ID_ATTR = AccessLogFilter.class.getName() + ".userId";
    static final String ORG_ID_ATTR = AccessLogFilter.class.getName() + ".orgId";
    static final String ORG_ID_CLAIM = "org_id";
    static final String LOCALE_ATTR = AccessLogFilter.class.getName() + ".locale";
    static final String LOCALE_CLAIM = "locale";

    private static final Logger log = LoggerFactory.getLogger(LOGGER);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        long start = System.nanoTime();
        AtomicReference<Throwable> error = new AtomicReference<>();
        return chain.filter(exchange)
                .doOnError(error::set)
                .doFinally(signal -> logAccess(exchange, start, error.get()));
    }

    private static void logAccess(ServerWebExchange exchange, long start, Throwable error) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        String correlationId = exchange.getAttribute(CorrelationIdFilter.ATTRIBUTE) instanceof CorrelationId id
                ? id.toString() : null;
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        try (MDC.MDCCloseable c = putOrNull(LogFields.CORRELATION_ID, correlationId);
                MDC.MDCCloseable u = putOrNull(LogFields.USER_ID, exchange.getAttribute(USER_ID_ATTR));
                MDC.MDCCloseable o = putOrNull(LogFields.ORG_ID, exchange.getAttribute(ORG_ID_ATTR))) {
            log.atInfo()
                    .addKeyValue("method", exchange.getRequest().getMethod().name())
                    .addKeyValue("path", exchange.getRequest().getPath().value())   // no query string
                    .addKeyValue("status", status(exchange, error))
                    .addKeyValue("durationMs", durationMs)
                    .addKeyValue("routeId", route != null ? route.getId() : null)
                    .log("access");
        }
    }

    /**
     * The response status; when the chain failed, the status {@link GatewayErrorWebExceptionHandler}
     * will write.
     */
    static Integer status(ServerWebExchange exchange, Throwable error) {
        if (error != null) {
            return GatewayErrorWebExceptionHandler.problem(error).status().value();
        }
        HttpStatusCode code = exchange.getResponse().getStatusCode();
        return code != null ? code.value() : null;
    }

    private static MDC.MDCCloseable putOrNull(String key, String value) {
        if (value == null) {
            MDC.remove(key);
            return null;
        }
        return MDC.putCloseable(key, value);
    }

    /**
     * A security-chain filter (after authentication) that records {@code sub} and {@code org_id}
     * of a valid JWT for the access line.
     */
    public static WebFilter principalCapture() {
        return (exchange, chain) -> ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(auth -> ((JwtAuthenticationToken) auth).getToken())
                .doOnNext(jwt -> record(exchange, jwt))
                .then(chain.filter(exchange));
    }

    private static void record(ServerWebExchange exchange, Jwt jwt) {
        if (jwt.getSubject() != null) {
            exchange.getAttributes().put(USER_ID_ATTR, jwt.getSubject());
        }
        String orgId = jwt.getClaimAsString(ORG_ID_CLAIM);
        if (orgId != null) {
            exchange.getAttributes().put(ORG_ID_ATTR, orgId);
        }
        String locale = jwt.getClaimAsString(LOCALE_CLAIM);
        if (locale != null) {
            exchange.getAttributes().put(LOCALE_ATTR, locale);
        }
    }

    /** JWT {@code sub} of a valid token on this request, else {@code null}. */
    public static String userId(ServerWebExchange exchange) {
        return exchange.getAttribute(USER_ID_ATTR);
    }

    /** JWT {@code org_id} of a valid token on this request, else {@code null}. */
    public static String orgId(ServerWebExchange exchange) {
        return exchange.getAttribute(ORG_ID_ATTR);
    }

    /** JWT {@code locale} claim of a valid token on this request (CLG-106), else {@code null}. */
    public static String localeClaim(ServerWebExchange exchange) {
        return exchange.getAttribute(LOCALE_ATTR);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
