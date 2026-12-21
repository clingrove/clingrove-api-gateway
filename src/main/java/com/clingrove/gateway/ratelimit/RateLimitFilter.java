package com.clingrove.gateway.ratelimit;

import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;

import com.clingrove.gateway.error.ProblemDetailsWriter;
import com.clingrove.gateway.routing.ClientAddress;
import com.clingrove.platform.core.correlation.CorrelationId;
import com.clingrove.platform.core.logging.LogFields;
import com.clingrove.platform.error.api.CommonErrorCodes;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import reactor.core.publisher.Mono;

/**
 * In-memory rate limiting per gateway instance (CLG-104, G2).
 *
 * <p>Gateway global filters run inside the Spring Security web filter chain, so the token is
 * already checked here. Key: the JWT {@code sub} for an authenticated request, otherwise the
 * client IP from {@link ClientAddress} (CLG-256): the TCP peer, or the right-most X-Forwarded-For
 * entry that is not a trusted proxy when the peer is one ({@code PLATFORM_TRUSTED_PROXIES}); with
 * an invalid entry, the TCP peer. Each
 * key has a Bucket4j token bucket in a bounded Caffeine cache. Over the limit: 429 Problem Details
 * ({@code common.rate-limited}, CLG-106) with {@code Retry-After}, the downstream is not called, and one structured log line is written.
 * Login throttling is Keycloak's job.
 *
 * <p>A route with metadata {@code rate-limit: intake} (the public intake host, CLG-175) uses its
 * own, lower limit {@code clingrove.rate-limit.intake}, always keyed on the same client IP.
 */
public class RateLimitFilter implements GlobalFilter, Ordered {

    /** After {@code ClientHeaderStripFilter}, before any routing filter. */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    static final String CORRELATION_HEADER = "X-Correlation-Id";

    /** Route metadata key choosing a limit; the only value is {@code intake}. */
    public static final String RATE_LIMIT_METADATA = "rate-limit";

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private final RateLimitProperties properties;
    private final Cache<String, Bucket> buckets;
    private final ProblemDetailsWriter problemWriter;

    public RateLimitFilter(RateLimitProperties properties, ProblemDetailsWriter problemWriter) {
        this.properties = properties;
        this.problemWriter = problemWriter;
        this.buckets = Caffeine.newBuilder()
                .maximumSize(properties.cache().maxKeys())
                .expireAfterAccess(properties.cache().idleExpiry())
                .build();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Mono<RateLimitKey> keyMono = isIntakeRoute(exchange)
                ? Mono.just(RateLimitKey.intake(clientIp(exchange)))
                : ReactiveSecurityContextHolder.getContext()
                        .map(SecurityContext::getAuthentication)
                        .filter(JwtAuthenticationToken.class::isInstance)
                        .map(auth -> RateLimitKey.user(subject((JwtAuthenticationToken) auth)))
                        .defaultIfEmpty(RateLimitKey.ip(clientIp(exchange)));
        return keyMono
                .flatMap(key -> {
                    ConsumptionProbe probe = bucket(key).tryConsumeAndReturnRemaining(1);
                    if (probe.isConsumed()) {
                        return chain.filter(exchange);
                    }
                    return reject(exchange, key, retryAfterSeconds(probe.getNanosToWaitForRefill()));
                });
    }

    private static boolean isIntakeRoute(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route != null && "intake".equals(String.valueOf(route.getMetadata().get(RATE_LIMIT_METADATA)));
    }

    Bucket bucket(RateLimitKey key) {
        return buckets.get(key.cacheKey(), k -> newBucket(key.type()));
    }

    private Bucket newBucket(RateLimitKey.Type type) {
        RateLimitProperties.Limit limit = switch (type) {
            case USER -> properties.user();
            case IP -> properties.anonymous();
            case INTAKE -> properties.intake();
        };
        return Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(limit.capacity())
                        .refillGreedy(limit.refillPerSecond(), Duration.ofSeconds(1))
                        .build())
                .build();
    }

    private Mono<Void> reject(ServerWebExchange exchange, RateLimitKey key, long retryAfter) {
        logRejected(exchange.getRequest(), key);
        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
        return problemWriter.write(exchange, HttpStatus.TOO_MANY_REQUESTS, CommonErrorCodes.RATE_LIMITED);
    }

    /**
     * One structured line per 429; the IP only when there is no logged-in user. {@code userId} and
     * {@code correlationId} are platform log fields written from the MDC (LogFields), so they are
     * set there for this one line instead of being added twice.
     */
    private static void logRejected(ServerHttpRequest request, RateLimitKey key) {
        try (MDC.MDCCloseable c = MDC.putCloseable(LogFields.CORRELATION_ID, correlationId(request));
                MDC.MDCCloseable u = key.type() == RateLimitKey.Type.USER
                        ? MDC.putCloseable(LogFields.USER_ID, key.value()) : null) {
            LoggingEventBuilder event = log.atWarn()
                    .addKeyValue("event", "RATE_LIMITED")
                    .addKeyValue("keyType", key.type().label());
            if (key.type() != RateLimitKey.Type.USER) {
                event = event.addKeyValue("clientIp", key.value());
            }
            event.addKeyValue("path", request.getPath().value())   // path only, no query string
                    .log("Rate limit exceeded");
        }
    }

    /** Seconds until a token is available, rounded up, at least 1. */
    static long retryAfterSeconds(long nanosToWait) {
        return Math.max(1, (nanosToWait + TimeUnit.SECONDS.toNanos(1) - 1) / TimeUnit.SECONDS.toNanos(1));
    }

    private static String subject(JwtAuthenticationToken auth) {
        String sub = auth.getToken().getSubject();
        return sub != null ? sub : auth.getName();
    }

    /** The visitor's address, or the connection address when X-Forwarded-For is invalid. */
    static String clientIp(ServerWebExchange exchange) {
        return ClientAddress.of(exchange).visitorOrConnection()
                .map(InetAddress::getHostAddress)
                .orElse("unknown");
    }

    /** Only a canonical UUID is accepted from the client, so the log cannot be injected into. */
    private static String correlationId(ServerHttpRequest request) {
        return CorrelationId.find()
                .orElseGet(() -> CorrelationId.parseOrNew(request.getHeaders().getFirst(CORRELATION_HEADER)))
                .toString();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    /** The bucket key: a user (JWT sub) or a client IP. */
    record RateLimitKey(Type type, String value) {

        enum Type {
            USER("user"), IP("ip"), INTAKE("intake");

            private final String label;

            Type(String label) {
                this.label = label;
            }

            String label() {
                return label;
            }
        }

        static RateLimitKey user(String sub) {
            return new RateLimitKey(Type.USER, sub);
        }

        static RateLimitKey ip(String ip) {
            return new RateLimitKey(Type.IP, ip);
        }

        /** Client IP on the intake host: a bucket separate from the general anonymous one. */
        static RateLimitKey intake(String ip) {
            return new RateLimitKey(Type.INTAKE, ip);
        }

        String cacheKey() {
            return type.label() + ":" + value;
        }
    }
}
