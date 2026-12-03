package com.clingrove.gateway.security;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Role rules per route (CLG-102; LLD-PLT-00 §10), bound from {@code clingrove.access-rules}.
 * Checked at startup: a rule with an empty field, an unknown HTTP method or an unknown role fails
 * the context with a message naming the rule.
 */
@ConfigurationProperties("clingrove")
public record AccessRulesProperties(List<AccessRule> accessRules) {

    static final Set<String> VALID_ROLES = Set.of(
            "ORG_ADMIN", "CENTER_ADMIN", "DOCTOR", "NURSE", "RECEPTIONIST", "BILLING_CLERK", "LAB",
            "SUPER_USER");   // platform app (CLG-125)

    static final Set<String> VALID_METHODS = Set.of(
            "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE");

    public AccessRulesProperties {
        accessRules = accessRules == null ? List.of() : List.copyOf(accessRules);
        for (int i = 0; i < accessRules.size(); i++) {
            AccessRule rule = accessRules.get(i);
            if (rule == null) {
                throw invalid(i, "rule is empty");
            }
            rule.validate(i);
        }
    }

    /** One rule: an Ant path pattern and HTTP methods -> the roles allowed (any of them). */
    public record AccessRule(String path, List<String> methods, List<String> roles) {

        public AccessRule {
            methods = methods == null ? List.of()
                    : methods.stream().map(m -> m == null ? "" : m.trim().toUpperCase(Locale.ROOT)).toList();
            roles = roles == null ? List.of()
                    : roles.stream().map(r -> r == null ? "" : r.trim()).toList();
        }

        void validate(int index) {
            if (path == null || path.isBlank()) {
                throw invalid(index, "path is empty");
            }
            if (!path.startsWith("/")) {
                throw invalid(index, "path '" + path + "' must start with '/'");
            }
            if (methods.isEmpty()) {
                throw invalid(index, "methods is empty (path " + path + ")");
            }
            if (roles.isEmpty()) {
                throw invalid(index, "roles is empty (path " + path + ")");
            }
            List<String> badMethods = methods.stream().filter(m -> !VALID_METHODS.contains(m)).toList();
            if (!badMethods.isEmpty()) {
                throw invalid(index, "unknown HTTP method(s) " + badMethods + " (path " + path
                        + "); known: " + VALID_METHODS.stream().sorted().toList());
            }
            List<String> badRoles = roles.stream().filter(r -> !VALID_ROLES.contains(r)).toList();
            if (!badRoles.isEmpty()) {
                throw invalid(index, "unknown role(s) " + badRoles + " (path " + path
                        + "); valid: " + VALID_ROLES.stream().sorted().toList());
            }
        }
    }

    private static IllegalArgumentException invalid(int index, String detail) {
        return new IllegalArgumentException("Invalid clingrove.access-rules[" + index + "]: " + detail);
    }
}
