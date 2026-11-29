package com.clingrove.gateway.security;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.ReactiveAuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.web.server.authorization.AuthorizationContext;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;

import com.clingrove.gateway.security.AccessRulesProperties.AccessRule;

import reactor.core.publisher.Mono;

/**
 * Role check per route for {@code /api/**} (CLG-102; LLD-PLT-00 §10). The first rule whose path
 * and method match decides: allow if the user has {@code ROLE_<role>} for any listed role.
 * Deny by default: no matching rule -> denied (403 for an authenticated user).
 */
final class AccessRulesAuthorizationManager implements ReactiveAuthorizationManager<AuthorizationContext> {

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private final List<AccessRule> rules;

    AccessRulesAuthorizationManager(List<AccessRule> rules) {
        this.rules = List.copyOf(rules);
    }

    @Override
    public Mono<AuthorizationResult> authorize(Mono<Authentication> authentication, AuthorizationContext context) {
        Optional<AccessRule> rule = findRule(context.getExchange());
        if (rule.isEmpty()) {
            return Mono.just(new AuthorizationDecision(false));
        }
        Set<String> allowed = rule.get().roles().stream().map(r -> "ROLE_" + r).collect(Collectors.toSet());
        return authentication
                .filter(Authentication::isAuthenticated)
                .map(auth -> auth.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(allowed::contains))
                .<AuthorizationResult>map(AuthorizationDecision::new)
                .defaultIfEmpty(new AuthorizationDecision(false));
    }

    Optional<AccessRule> findRule(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        String method = exchange.getRequest().getMethod().name();
        return rules.stream()
                .filter(r -> r.methods().contains(method) && MATCHER.match(r.path(), path))
                .findFirst();
    }
}
