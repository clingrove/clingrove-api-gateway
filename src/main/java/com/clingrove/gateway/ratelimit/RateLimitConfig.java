package com.clingrove.gateway.ratelimit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.clingrove.gateway.error.ProblemDetailsWriter;

/** Rate limiting (CLG-104): binds {@code clingrove.rate-limit} and registers the filter. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

    @Bean
    RateLimitFilter rateLimitFilter(RateLimitProperties properties, ProblemDetailsWriter problemWriter) {
        return new RateLimitFilter(properties, problemWriter);
    }
}
