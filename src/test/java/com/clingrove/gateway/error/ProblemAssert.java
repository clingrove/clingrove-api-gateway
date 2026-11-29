package com.clingrove.gateway.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;

import com.clingrove.gateway.logging.CorrelationIdFilter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared checks of a gateway Problem Details response (CLG-106). */
public final class ProblemAssert {

    /** Never in a body: exception names, stack frames, addresses, JWT failure texts. */
    static final String[] FORBIDDEN_TEXT = {"Exception", "exception", "java.", "at com.", "at org.",
            "127.0.0.1", "localhost", "downstream-missing", ".invalid", "secret-db", "Jwt", "jwt", "JWT",
            "signature", "Signature", "expired", "invalid_token", "error_description", "Bearer"};

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Properties EN = bundle("en");
    private static final Properties AR = bundle("ar");

    private ProblemAssert() {
    }

    static String title(String code, String lang) {
        return ("en".equals(lang) ? EN : AR).getProperty(code);
    }

    /** Checks status, content type, type/code/title, correlationId and that nothing leaks. */
    public static JsonNode assertProblem(EntityExchangeResult<byte[]> result, int status, String code, String lang) {
        assertThat(result.getStatus().value()).isEqualTo(status);
        assertThat(result.getResponseHeaders().getContentType()).isNotNull()
                .satisfies(type -> assertThat(type.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue());
        assertThat(result.getResponseHeaders().getFirst(HttpHeaders.CONTENT_LANGUAGE)).isEqualTo(lang);

        String raw = new String(result.getResponseBodyContent(), StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain(FORBIDDEN_TEXT);

        JsonNode body = JSON.readTree(raw);
        assertThat(body.get("status").asInt()).isEqualTo(status);
        assertThat(body.get("code").asString()).isEqualTo(code);
        assertThat(body.get("type").asString()).isEqualTo(ProblemDetailsWriter.TYPE_PREFIX + code);
        assertThat(body.get("title").asString()).isNotBlank().isEqualTo(title(code, lang));
        String correlationId = result.getResponseHeaders().getFirst(CorrelationIdFilter.HEADER);
        assertThat(correlationId).isNotBlank();
        assertThat(body.get("correlationId").asString()).isEqualTo(correlationId);
        return body;
    }

    private static Properties bundle(String lang) {
        Properties props = new Properties();
        try (Reader reader = new InputStreamReader(ProblemAssert.class.getClassLoader()
                .getResourceAsStream("clingrove/messages_" + lang + ".properties"), StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return props;
    }
}
