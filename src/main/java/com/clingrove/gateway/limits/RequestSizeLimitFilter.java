package com.clingrove.gateway.limits;

import java.util.concurrent.atomic.AtomicLong;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ServerWebExchange;

import com.clingrove.gateway.error.ProblemDetailsWriter;
import com.clingrove.platform.error.api.CommonErrorCodes;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Request body size limit for every route (CLG-107, A8): {@code clingrove.gateway.max-request-size}
 * (1 MB) by default, raised per route with the route metadata {@code max-request-size} (20 MB on
 * upload routes). Over the limit -> 413 {@code common.payload-too-large} as Problem Details.
 *
 * <p>Used instead of Spring Cloud Gateway's {@code RequestSize} filter, because a route's
 * {@code RequestSize} is added next to a default one (both apply, so a 1 MB default would block
 * uploads) and it only checks {@code Content-Length}.
 *
 * <ul>
 *   <li>With {@code Content-Length}: checked before anything is forwarded.</li>
 *   <li>Without it (chunked body): the bytes are counted while they are forwarded; past the limit
 *       the body fails with {@link DataBufferLimitException}, which the error handler turns into
 *       413. The downstream may have received part of the body by then.</li>
 * </ul>
 */
@Component
public class RequestSizeLimitFilter implements GlobalFilter, Ordered {

    /** Route metadata key that overrides the default limit, e.g. {@code 20MB}. */
    public static final String MAX_REQUEST_SIZE_METADATA = "max-request-size";

    private final long defaultLimit;
    private final ProblemDetailsWriter writer;

    public RequestSizeLimitFilter(@Value("${clingrove.gateway.max-request-size:1MB}") DataSize defaultLimit,
            ProblemDetailsWriter writer) {
        this.defaultLimit = defaultLimit.toBytes();
        this.writer = writer;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long limit = limit(exchange);
        ServerHttpRequest request = exchange.getRequest();
        long contentLength = request.getHeaders().getContentLength();
        if (contentLength > limit) {
            return writer.write(exchange, HttpStatus.CONTENT_TOO_LARGE, CommonErrorCodes.PAYLOAD_TOO_LARGE);
        }
        if (contentLength < 0 && request.getHeaders().containsHeader(HttpHeaders.TRANSFER_ENCODING)) {
            return chain.filter(exchange.mutate().request(limited(request, limit)).build());
        }
        return chain.filter(exchange);
    }

    private long limit(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        Object value = route == null ? null : route.getMetadata().get(MAX_REQUEST_SIZE_METADATA);
        return value == null ? defaultLimit : DataSize.parse(value.toString()).toBytes();
    }

    private static ServerHttpRequest limited(ServerHttpRequest request, long limit) {
        AtomicLong read = new AtomicLong();
        return new ServerHttpRequestDecorator(request) {
            @Override
            public Flux<DataBuffer> getBody() {
                return super.getBody().handle((buffer, sink) -> {
                    if (read.addAndGet(buffer.readableByteCount()) > limit) {
                        DataBufferUtils.release(buffer);
                        sink.error(new DataBufferLimitException("Request body exceeds " + limit + " bytes"));
                    } else {
                        sink.next(buffer);
                    }
                });
            }
        };
    }

    @Override
    public int getOrder() {
        // After the rate limit, before routing to the downstream.
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }
}
