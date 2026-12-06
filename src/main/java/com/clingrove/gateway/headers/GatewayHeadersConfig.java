package com.clingrove.gateway.headers;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one {@link GatewayResponseHeadersWriter}, shared by the security chain and HostAccessFilter.
 * A missing or invalid {@code clingrove.gateway.csp.auth-origin} stops startup (CLG-144).
 */
@Configuration(proxyBeanMethods = false)
public class GatewayHeadersConfig {

    @Bean
    GatewayResponseHeadersWriter gatewayResponseHeadersWriter(
            @Value("${clingrove.gateway.hsts.enabled:false}") boolean hstsEnabled,
            @Value("${" + GatewayResponseHeadersWriter.AUTH_ORIGIN_PROPERTY + "}") String authOrigin) {
        return new GatewayResponseHeadersWriter(hstsEnabled, authOrigin);
    }
}
