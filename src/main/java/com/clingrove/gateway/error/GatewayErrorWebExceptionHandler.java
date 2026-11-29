package com.clingrove.gateway.error;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.channels.UnresolvedAddressException;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;

import com.clingrove.platform.error.api.CommonErrorCodes;

import reactor.core.publisher.Mono;

/**
 * Every error that leaves the gateway's handler chain as an exception becomes a Problem Details
 * response (CLG-106, A6). Runs before Boot's default handler, whose body would show the exception
 * message and the downstream address.
 *
 * <pre>
 * no route (404)                         -> 404 common.not-found
 * request too large (413)                -> 413 common.payload-too-large
 * downstream refused / unknown host      -> 503 common.service-unavailable
 * downstream response timeout (504)      -> 504 common.service-unavailable (no gateway-timeout code)
 * anything else                          -> 500 common.internal-error
 * </pre>
 *
 * <p>The exception is logged on the server only; the body has fixed texts.
 */
@Component
@Order(-2)   // before DefaultErrorWebExceptionHandler (-1)
public class GatewayErrorWebExceptionHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorWebExceptionHandler.class);

    private final ProblemDetailsWriter writer;

    public GatewayErrorWebExceptionHandler(ProblemDetailsWriter writer) {
        this.writer = writer;
    }

    /** The status and code a failure is answered with. */
    public record Problem(HttpStatus status, String code) {
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        Problem problem = problem(ex);
        logFailure(problem, ex);
        exchange.getResponse().getHeaders().clearContentHeaders();
        return writer.write(exchange, problem.status(), problem.code());
    }

    public static Problem problem(Throwable ex) {
        if (hasCause(ex, TimeoutException.class)
                || hasCause(ex, io.netty.handler.timeout.TimeoutException.class)) {
            return new Problem(HttpStatus.GATEWAY_TIMEOUT, CommonErrorCodes.SERVICE_UNAVAILABLE);
        }
        if (hasCause(ex, ConnectException.class) || hasCause(ex, UnknownHostException.class)
                || hasCause(ex, UnresolvedAddressException.class)) {
            return new Problem(HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCodes.SERVICE_UNAVAILABLE);
        }
        if (hasCause(ex, DataBufferLimitException.class)) {
            return new Problem(HttpStatus.CONTENT_TOO_LARGE, CommonErrorCodes.PAYLOAD_TOO_LARGE);
        }
        if (ex instanceof ErrorResponse response) {
            HttpStatus status = HttpStatus.resolve(response.getStatusCode().value());
            if (status != null) {
                return switch (status) {
                    case NOT_FOUND -> new Problem(status, CommonErrorCodes.NOT_FOUND);
                    case CONTENT_TOO_LARGE -> new Problem(status, CommonErrorCodes.PAYLOAD_TOO_LARGE);
                    case METHOD_NOT_ALLOWED -> new Problem(status, CommonErrorCodes.METHOD_NOT_ALLOWED);
                    case UNSUPPORTED_MEDIA_TYPE -> new Problem(status, CommonErrorCodes.UNSUPPORTED_MEDIA_TYPE);
                    case BAD_REQUEST -> new Problem(status, CommonErrorCodes.VALIDATION_FAILED);
                    case UNAUTHORIZED -> new Problem(status, CommonErrorCodes.UNAUTHORIZED);
                    case FORBIDDEN -> new Problem(status, CommonErrorCodes.FORBIDDEN);
                    case TOO_MANY_REQUESTS -> new Problem(status, CommonErrorCodes.RATE_LIMITED);
                    case SERVICE_UNAVAILABLE -> new Problem(status, CommonErrorCodes.SERVICE_UNAVAILABLE);
                    case GATEWAY_TIMEOUT -> new Problem(status, CommonErrorCodes.SERVICE_UNAVAILABLE);
                    default -> internal();
                };
            }
        }
        return internal();
    }

    private static Problem internal() {
        return new Problem(HttpStatus.INTERNAL_SERVER_ERROR, CommonErrorCodes.INTERNAL_ERROR);
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static void logFailure(Problem problem, Throwable ex) {
        if (problem.status() == HttpStatus.INTERNAL_SERVER_ERROR) {
            log.error("Unhandled gateway error", ex);
        } else if (problem.status().is5xxServerError()) {
            log.warn("Downstream failure: {} {}", problem.status().value(), ex.toString());
        }
    }
}
