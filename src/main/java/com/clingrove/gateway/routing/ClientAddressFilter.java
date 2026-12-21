package com.clingrove.gateway.routing;

import com.clingrove.gateway.logging.AccessLogFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Resolves the client address once per request (CLG-256) and stores it as
 * {@link ClientAddress#ATTRIBUTE}. Runs before {@link HostAccessFilter} and before the gateway
 * filters, because {@code ClientHeaderStripFilter} removes X-Forwarded-For before the rate limit
 * filter runs.
 */
@Component
@EnableConfigurationProperties(HostRoutingProperties.class)
public class ClientAddressFilter implements WebFilter, Ordered {

    /** After CorrelationIdFilter and AccessLogFilter, before HostAccessFilter. */
    public static final int ORDER = AccessLogFilter.ORDER + 1;

    private final ClientAddressResolver resolver;

    public ClientAddressFilter(HostRoutingProperties properties) {
        this.resolver = ClientAddressResolver.of(properties);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getAttributes().put(ClientAddress.ATTRIBUTE, resolver.resolve(exchange.getRequest()));
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
