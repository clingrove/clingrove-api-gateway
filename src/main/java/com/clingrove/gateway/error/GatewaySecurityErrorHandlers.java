package com.clingrove.gateway.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.clingrove.gateway.logging.AccessLogFilter;
import com.clingrove.gateway.logging.CorrelationIdFilter;
import com.clingrove.platform.core.correlation.CorrelationId;
import com.clingrove.platform.core.logging.LogFields;
import com.clingrove.platform.error.api.CommonErrorCodes;

import reactor.core.publisher.Mono;

/**
 * 401 and 403 from Spring Security as Problem Details (CLG-106, A6), each with one structured log
 * line {@code event=ACCESS_DENIED} (status, method, path without query, userId, orgId,
 * correlationId). The token failure reason is neither in the body, nor in
 * {@code WWW-Authenticate}, nor in the log. Forwarding to audit-service comes later.
 */
@Component
public class GatewaySecurityErrorHandlers {

    static final String LOGGER = "clingrove.security";

    private static final Logger log = LoggerFactory.getLogger(LOGGER);

    private final ProblemDetailsWriter writer;

    public GatewaySecurityErrorHandlers(ProblemDetailsWriter writer) {
        this.writer = writer;
    }

    /** 401: missing or invalid token. */
    public ServerAuthenticationEntryPoint entryPoint() {
        return (exchange, ex) -> deny(exchange, HttpStatus.UNAUTHORIZED, CommonErrorCodes.UNAUTHORIZED);
    }

    /** 403: valid token, but no role rule allows the request. */
    public ServerAccessDeniedHandler accessDeniedHandler() {
        return (exchange, ex) -> deny(exchange, HttpStatus.FORBIDDEN, CommonErrorCodes.FORBIDDEN);
    }

    private Mono<Void> deny(ServerWebExchange exchange, HttpStatus status, String code) {
        logDenied(exchange, status);
        if (status == HttpStatus.UNAUTHORIZED) {
            // RFC 6750 challenge without error / error_description.
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return writer.write(exchange, status, code);
    }

    static void logDenied(ServerWebExchange exchange, HttpStatus status) {
        String correlationId = exchange.getAttribute(CorrelationIdFilter.ATTRIBUTE) instanceof CorrelationId id
                ? id.toString() : null;
        try (MDC.MDCCloseable c = putOrNull(LogFields.CORRELATION_ID, correlationId);
                MDC.MDCCloseable u = putOrNull(LogFields.USER_ID, AccessLogFilter.userId(exchange));
                MDC.MDCCloseable o = putOrNull(LogFields.ORG_ID, AccessLogFilter.orgId(exchange))) {
            log.atWarn()
                    .addKeyValue("event", "ACCESS_DENIED")
                    .addKeyValue("status", status.value())
                    .addKeyValue("method", exchange.getRequest().getMethod().name())
                    .addKeyValue("path", exchange.getRequest().getPath().value())   // no query string
                    .log("Access denied");
        }
    }

    private static MDC.MDCCloseable putOrNull(String key, String value) {
        if (value == null) {
            MDC.remove(key);
            return null;
        }
        return MDC.putCloseable(key, value);
    }
}
