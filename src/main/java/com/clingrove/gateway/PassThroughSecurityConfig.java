package com.clingrove.gateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

/**
 * No gateway security yet (CLG-100): without this chain Boot's default would answer 401 with
 * HTTP Basic. Requests pass through unchanged and the upstream validates the JWT. Replaced by
 * JWT validation at the gateway in a later task.
 */
@Configuration(proxyBeanMethods = false)
class PassThroughSecurityConfig {

    @Bean
    SecurityWebFilterChain passThroughSecurity(ServerHttpSecurity http) {
        return http
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .build();
    }
}
