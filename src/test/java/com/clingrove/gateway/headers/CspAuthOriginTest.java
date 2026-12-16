package com.clingrove.gateway.headers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** clingrove.gateway.csp.auth-origin is validated at startup (CLG-144). */
class CspAuthOriginTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(GatewayHeadersConfig.class);

    @Test
    void validOriginBuildsPolicy() {
        runner.withPropertyValues("clingrove.gateway.csp.auth-origin=https://auth.example.com:8443")
                .run(ctx -> assertThat(ctx.getBean(GatewayResponseHeadersWriter.class).csp())
                        .isEqualTo("default-src 'self'; img-src 'self' data: blob:; connect-src 'self' https://auth.example.com:8443; "
                                + "frame-src 'self' https://auth.example.com:8443; frame-ancestors 'none'; "
                                + "object-src 'none'; base-uri 'self'"));
    }

    @Test
    void missingOriginFailsStartup() {
        runner.run(ctx -> assertThat(ctx).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "127.0.0.1:8180", "ftp://kc:21", "http://kc:8180/realms/clingrove",
            "http://kc:8180/", "http://kc?x=1", "http://user@kc", "http://", "http://kc 1"})
    void invalidOriginFailsStartup(String origin) {
        runner.withPropertyValues("clingrove.gateway.csp.auth-origin=" + origin)
                .run(ctx -> assertThat(ctx).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("clingrove.gateway.csp.auth-origin"));
    }

    @Test
    void invalidOriginMessageNamesProperty() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> GatewayResponseHeadersWriter.csp("http://kc:8180/path"))
                .withMessageContaining("clingrove.gateway.csp.auth-origin");
    }
}
