package com.clingrove.gateway.error;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.clingrove.gateway.logging.AccessLogFilter;
import com.clingrove.gateway.logging.CorrelationIdFilter;
import com.clingrove.platform.core.correlation.CorrelationId;

import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the Clingrove RFC 9457 Problem Details body (CLG-106, A6; same shape as the services,
 * LLD-PLT-02):
 *
 * <pre>
 * { "type": "https://errors.clingrove/&lt;code&gt;", "title": "&lt;localised text&gt;", "status": 401,
 *   "code": "&lt;code&gt;", "correlationId": "&lt;uuid&gt;" }
 * </pre>
 *
 * <p>Codes are {@code CommonErrorCodes} of clingrove-platform-error; the title comes from that
 * lib's {@code clingrove/messages_ar|en} bundles. Locale: {@code Accept-Language}, then the token's
 * {@code locale} claim, then {@code clingrove.core.default-locale} (platform-core, {@code ar}). Only
 * fixed texts go into the body: never exception messages, stack traces, downstream names or
 * token failure reasons.
 */
@Component
public class ProblemDetailsWriter {

    /** Prefix of the {@code type} URI, as in the services; the code is appended. */
    public static final String TYPE_PREFIX = "https://errors.clingrove/";

    /** Base name of the error lib's message bundles. */
    static final String LIB_BUNDLE = "clingrove/messages";

    /** Supported response languages. */
    static final List<String> SUPPORTED = List.of("ar", "en");

    private final ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Locale defaultLocale;

    public ProblemDetailsWriter(@Value("${clingrove.core.default-locale:ar}") String defaultLocale) {
        this.defaultLocale = Locale.forLanguageTag(defaultLocale);
        messages.setBasename(LIB_BUNDLE);
        messages.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messages.setFallbackToSystemLocale(false);
    }

    /**
     * Writes the problem as the whole response. Headers already set (e.g. {@code Retry-After},
     * security headers) are kept. Nothing is written once the response is committed.
     */
    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String code) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();
        }
        Locale locale = locale(exchange);
        byte[] bytes = json.writeValueAsBytes(body(exchange, status, code, locale));
        response.setStatusCode(status);
        HttpHeaders headers = response.getHeaders();
        headers.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        headers.setContentLength(bytes.length);
        headers.set(HttpHeaders.CONTENT_LANGUAGE, locale.toLanguageTag());
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    Map<String, Object> body(ServerWebExchange exchange, HttpStatus status, String code, Locale locale) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", TYPE_PREFIX + code);
        body.put("title", title(code, locale));
        body.put("status", status.value());
        body.put("code", code);
        if (exchange.getAttribute(CorrelationIdFilter.ATTRIBUTE) instanceof CorrelationId id) {
            body.put("correlationId", id.toString());
        }
        return body;
    }

    String title(String code, Locale locale) {
        try {
            return messages.getMessage(code, null, locale);
        } catch (NoSuchMessageException ex) {
            return code;
        }
    }

    /** Accept-Language, then the token {@code locale} claim, then the default locale. */
    Locale locale(ServerWebExchange exchange) {
        return fromAcceptLanguage(exchange.getRequest().getHeaders().getFirst(HttpHeaders.ACCEPT_LANGUAGE))
                .or(() -> Optional.ofNullable(AccessLogFilter.localeClaim(exchange))
                        .map(tag -> Locale.forLanguageTag(tag.replace('_', '-')))
                        .flatMap(ProblemDetailsWriter::supported))
                .orElse(defaultLocale);
    }

    static Optional<Locale> fromAcceptLanguage(String header) {
        if (header == null || header.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(Locale.lookupTag(Locale.LanguageRange.parse(header), SUPPORTED))
                    .map(Locale::forLanguageTag);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static Optional<Locale> supported(Locale locale) {
        return SUPPORTED.contains(locale.getLanguage())
                ? Optional.of(Locale.forLanguageTag(locale.getLanguage()))
                : Optional.empty();
    }
}
