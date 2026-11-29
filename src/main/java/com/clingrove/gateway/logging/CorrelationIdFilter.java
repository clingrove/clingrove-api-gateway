package com.clingrove.gateway.logging;

import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import com.clingrove.platform.core.correlation.CorrelationId;
import com.clingrove.platform.core.propagation.CorrelationIdAccessor;

import reactor.core.publisher.Mono;
import reactor.util.context.Context;

/**
 * Correlation ID for every request (CLG-105, A5).
 *
 * <p>An incoming {@code X-Correlation-Id} is kept only when it is a canonical UUID; otherwise a
 * new UUID is generated. The value replaces the request header (so the downstream gets it), is
 * set on the response, and goes into the Reactor context under the platform-core
 * {@link CorrelationIdAccessor} key. With automatic context propagation
 * ({@code spring.reactor.context-propagation=auto}) core's accessor puts it in MDC key
 * {@code correlationId} for gateway log lines. Not secret, no PHI, never a Loki label.
 *
 * <p>A {@link WebFilter} at highest precedence, so it runs before Spring Security and requests
 * rejected there (401/403) carry the ID too.
 */
@Component
public class CorrelationIdFilter implements WebFilter, Ordered {

    public static final String HEADER = "X-Correlation-Id";

    /** Exchange attribute holding the {@link CorrelationId} of this request. */
    public static final String ATTRIBUTE = CorrelationIdFilter.class.getName() + ".id";

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        CorrelationId id = CorrelationId.parseOrNew(exchange.getRequest().getHeaders().getFirst(HEADER));
        String value = id.toString();
        ServerWebExchange mutated = exchange.mutate()
                .request(request -> request.headers(headers -> headers.set(HEADER, value)))
                .build();
        mutated.getAttributes().put(ATTRIBUTE, id);
        // Set at commit time, so a header copied from the downstream response cannot replace it.
        mutated.getResponse().beforeCommit(() -> {
            mutated.getResponse().getHeaders().set(HEADER, value);
            return Mono.empty();
        });
        return chain.filter(mutated).contextWrite(Context.of(CorrelationIdAccessor.KEY, id));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
