package com.clingrove.gateway.logging;

import org.springframework.boot.reactor.netty.NettyServerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Reactor Netty's access log is always off (CLG-105, A7): it would log the full URI with the
 * query string. Set in code so {@code -Dreactor.netty.http.server.accessLogEnabled=true} cannot
 * turn it on. {@link AccessLogFilter} writes the only access line.
 */
@Configuration(proxyBeanMethods = false)
public class NettyAccessLogConfig {

    @Bean
    NettyServerCustomizer disableNettyAccessLog() {
        return server -> server.accessLog(false);
    }
}
