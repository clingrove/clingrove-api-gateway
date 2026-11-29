package com.clingrove.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** Claim "roles" -> ROLE_&lt;value&gt;; scopes and other claims give no authorities. */
class RolesAuthenticationConverterTest {

    @Test
    void rolesBecomePrefixedAuthoritiesOnly() {
        Jwt jwt = Jwt.withTokenValue("t")
                .header("alg", "RS256")
                .subject("u")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .claim("roles", List.of("DOCTOR", "ORG_ADMIN"))
                .claim("scope", "openid profile email")
                .build();

        AbstractAuthenticationToken auth = GatewaySecurityConfig.rolesAuthenticationConverter().convert(jwt).block();

        assertThat(auth.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_DOCTOR", "ROLE_ORG_ADMIN");
    }

    @Test
    void noRolesClaimGivesNoAuthorities() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("u")
                .claim("scope", "openid").build();

        AbstractAuthenticationToken auth = GatewaySecurityConfig.rolesAuthenticationConverter().convert(jwt).block();

        assertThat(auth.getAuthorities()).isEmpty();
    }
}
