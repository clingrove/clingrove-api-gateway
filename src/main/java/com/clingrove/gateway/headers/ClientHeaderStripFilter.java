package com.clingrove.gateway.headers;

import java.util.List;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

/**
 * Removes headers a client must never set, before routing (CLG-103, A4).
 *
 * <ul>
 *   <li>{@code X-Clingrove-Org-Id}: always stripped from external requests (LLD-PLT-03 §3.3).</li>
 *   <li>{@code X-Forwarded-*} and {@code Forwarded}: the gateway sets its own values
 *       ({@link GatewayForwardedHeadersFilter}). The client IP from trusted proxies is read
 *       before this, by {@code ClientAddressFilter} (CLG-256).</li>
 * </ul>
 */
@Component
public class ClientHeaderStripFilter implements GlobalFilter, Ordered {

    public static final String ORG_ID = "X-Clingrove-Org-Id";

    static final List<String> STRIPPED = List.of(
            ORG_ID,
            "X-Forwarded-For",
            "X-Forwarded-Host",
            "X-Forwarded-Proto",
            "X-Forwarded-Port",
            "Forwarded");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerWebExchange stripped = exchange.mutate()
                .request(request -> request.headers(headers -> STRIPPED.forEach(headers::remove)))
                .build();
        return chain.filter(stripped);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
