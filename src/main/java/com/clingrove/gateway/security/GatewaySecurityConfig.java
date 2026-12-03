package com.clingrove.gateway.security;

import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtGrantedAuthoritiesConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;

import com.clingrove.gateway.error.GatewaySecurityErrorHandlers;
import com.clingrove.gateway.headers.GatewayResponseHeadersWriter;
import com.clingrove.gateway.logging.AccessLogFilter;

import reactor.core.publisher.Mono;

/**
 * JWT check at the gateway (CLG-101; HLD §8.2 zero trust, LLD-PLT-03 §3.1). Every service checks
 * the token again; the gateway relays the Authorization header unchanged.
 *
 * <p>Checks: signature from the JWK set (fetched from KC_JWK_SET_URI and cached by the decoder),
 * {@code iss} = KC_ISSUER_URI, {@code aud} contains {@code clingrove.security.audience},
 * {@code exp}/{@code nbf} with 30 s clock skew. Stateless, bearer tokens only.
 *
 * <p>After authentication, {@code /api/**} goes through the role rules in
 * {@code clingrove.access-rules} (CLG-102): no matching rule -> 403.
 *
 * <p>Response headers (CLG-103, A4) come from {@link GatewayResponseHeadersWriter}; the Spring
 * Security defaults it replaces are switched off so each header has one fixed value.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AccessRulesProperties.class)
public class GatewaySecurityConfig {

    static final Duration CLOCK_SKEW = Duration.ofSeconds(30);
    static final String ROLES_CLAIM = "roles";

    @Bean
    SecurityWebFilterChain gatewaySecurity(ServerHttpSecurity http, ReactiveJwtDecoder jwtDecoder,
            AccessRulesProperties accessRules,
            GatewaySecurityErrorHandlers errorHandlers,
            @Value("${clingrove.gateway.hsts.enabled:false}") boolean hstsEnabled) {
        var roleRules = new AccessRulesAuthorizationManager(accessRules.accessRules());
        return http
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers("/api/**").access(roleRules)   // deny by default
                        .anyExchange().permitAll())   // web apps (static, CLG-125)
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt
                        .jwtDecoder(jwtDecoder)
                        .jwtAuthenticationConverter(rolesAuthenticationConverter()))
                        .authenticationEntryPoint(errorHandlers.entryPoint())
                        .accessDeniedHandler(errorHandlers.accessDeniedHandler()))
                // 401 / 403 as Problem Details with an ACCESS_DENIED log line (CLG-106).
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(errorHandlers.entryPoint())
                        .accessDeniedHandler(errorHandlers.accessDeniedHandler()))
                .headers(headers -> headers
                        .contentTypeOptions(ServerHttpSecurity.HeaderSpec.ContentTypeOptionsSpec::disable)
                        .frameOptions(ServerHttpSecurity.HeaderSpec.FrameOptionsSpec::disable)
                        .cache(ServerHttpSecurity.HeaderSpec.CacheSpec::disable)
                        .hsts(ServerHttpSecurity.HeaderSpec.HstsSpec::disable)
                        .writer(new GatewayResponseHeadersWriter(hstsEnabled)))
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                // sub and org_id for the access line (CLG-105), also when authorization says 403.
                .addFilterBefore(AccessLogFilter.principalCapture(), SecurityWebFiltersOrder.AUTHORIZATION)
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .build();
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuerUri,
            @Value("${clingrove.security.audience:clingrove-api}") String audience) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(jwtValidator(issuerUri, audience));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> jwtValidator(String issuerUri, String audience) {
        return new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(CLOCK_SKEW),
                new JwtIssuerValidator(issuerUri),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                        aud -> aud != null && aud.contains(audience)));
    }

    /** Flat claim "roles" -> ROLE_&lt;value&gt;; no scope or other prefixless authorities. */
    static Converter<Jwt, Mono<AbstractAuthenticationToken>> rolesAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(ROLES_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        ReactiveJwtAuthenticationConverter converter = new ReactiveJwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(
                new ReactiveJwtGrantedAuthoritiesConverterAdapter(authorities));
        return converter;
    }
}
