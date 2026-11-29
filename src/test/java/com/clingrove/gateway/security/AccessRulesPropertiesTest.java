package com.clingrove.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Startup validation of clingrove.access-rules (CLG-102): bad rules stop the context. */
class AccessRulesPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AccessRulesProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(Config.class);

    private static final String PATH = "clingrove.access-rules[0].path=/api/v1/x/**";
    private static final String GET = "clingrove.access-rules[0].methods=GET";
    private static final String DOCTOR = "clingrove.access-rules[0].roles=DOCTOR";

    @Test
    void validRulesBind() {
        runner.withPropertyValues(PATH, "clingrove.access-rules[0].methods=get,POST", DOCTOR)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    var rule = ctx.getBean(AccessRulesProperties.class).accessRules().getFirst();
                    assertThat(rule.methods()).containsExactly("GET", "POST");
                });
    }

    @Test
    void unknownRoleFailsStartup() {
        expectFailure("unknown role(s) [SURGEON]", PATH, GET, "clingrove.access-rules[0].roles=DOCTOR,SURGEON");
    }

    @Test
    void unknownMethodFailsStartup() {
        expectFailure("unknown HTTP method(s) [FETCH]", PATH, "clingrove.access-rules[0].methods=FETCH", DOCTOR);
    }

    @Test
    void emptyPathFailsStartup() {
        expectFailure("path is empty", GET, DOCTOR);
    }

    @Test
    void emptyMethodsFailsStartup() {
        expectFailure("methods is empty", PATH, DOCTOR);
    }

    @Test
    void emptyRolesFailsStartup() {
        expectFailure("roles is empty", PATH, GET);
    }

    private void expectFailure(String message, String... properties) {
        runner.withPropertyValues(properties).run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).rootCause()
                    .hasMessageContaining("clingrove.access-rules[0]")
                    .hasMessageContaining(message);
        });
    }
}
