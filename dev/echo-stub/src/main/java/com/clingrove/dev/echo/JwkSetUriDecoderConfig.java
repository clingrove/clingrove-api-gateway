package com.clingrove.dev.echo;

import com.clingrove.platform.http.internal.security.ClingroveSecurityProperties;
import com.clingrove.platform.http.internal.security.SecurityConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Workaround: clingrove-platform-http 1.0.0 builds its JwtDecoder from issuer-uri discovery only
 * and ignores jwk-set-uri. Tokens carry iss http://127.0.0.1:8180/... (the laptop address), which
 * is not reachable from inside Docker, so keys must come from the internal Keycloak address.
 * This decoder fetches keys from jwk-set-uri and reuses the lib's own validators (issuer, audience,
 * clock skew). Remove once platform-http honours jwk-set-uri.
 */
@Configuration(proxyBeanMethods = false)
class JwkSetUriDecoderConfig {

    @Bean
    JwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuerUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
            ClingroveSecurityProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(SecurityConfig.jwtValidator(issuerUri, properties));
        return decoder;
    }
}
