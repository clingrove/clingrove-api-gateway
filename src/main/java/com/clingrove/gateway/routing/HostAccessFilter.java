package com.clingrove.gateway.routing;

import com.clingrove.gateway.error.ProblemDetailsWriter;
import com.clingrove.gateway.headers.ClientHeaderStripFilter;
import com.clingrove.gateway.headers.GatewayResponseHeadersWriter;
import com.clingrove.platform.error.api.CommonErrorCodes;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Host checks before authentication (CLG-125; LLD-TA-01 §10.1). Answers 404
 * {@code common.not-found}, the same as an unknown path, so neither host reveals the other:
 *
 * <ul>
 *   <li>platform host from a client IP outside {@code clingrove.gateway.platform.allowed-cidrs};
 *   <li>platform host, an {@code /api/**} path outside {@code /api/v1/platform/**};
 *   <li>app host, a path under {@code /api/v1/platform/**} or {@code /api/v1/public/intake/**};
 *   <li>intake host (CLG-175), an {@code /api/**} path outside {@code /api/v1/public/intake/**};
 *   <li>intake host (CLG-247), a method other than GET or HEAD outside {@code /api/**}.
 * </ul>
 *
 * <p>On the intake host (public, no authentication) the intake API goes to the patient service
 * and GET/HEAD outside {@code /api/**} go to the intake web app (route {@code web-intake}).
 * {@code Authorization} and {@code X-Clingrove-Org-Id} are removed here for every request that
 * passes, before Spring Security sees it.
 *
 * <p>Role checks stay in {@code clingrove.access-rules} (deny by default). The client IP comes from
 * {@link ClientAddressFilter} (CLG-256): the TCP peer, or X-Forwarded-For when the peer is a
 * configured trusted proxy; an invalid X-Forwarded-For entry is refused (404). Runs after the
 * correlation ID, access log and client address filters, so a 404 here is logged like any other.
 */
@Component
@EnableConfigurationProperties(HostRoutingProperties.class)
public class HostAccessFilter implements WebFilter, Ordered {

    /** After CorrelationIdFilter, AccessLogFilter and ClientAddressFilter, before Spring Security (-100). */
    public static final int ORDER = ClientAddressFilter.ORDER + 1;

    static final String PLATFORM_API = "/api/v1/platform";
    static final String INTAKE_API = "/api/v1/public/intake";

    private final String appHost;
    private final String platformHost;
    private final String intakeHost;
    private final List<CidrMatcher> allowed;
    private final ProblemDetailsWriter problemWriter;
    private final GatewayResponseHeadersWriter headersWriter;

    public HostAccessFilter(HostRoutingProperties properties, ProblemDetailsWriter problemWriter,
            GatewayResponseHeadersWriter headersWriter) {
        this.appHost = properties.hosts().app();
        this.platformHost = properties.hosts().platform();
        this.intakeHost = properties.hosts().intake();
        this.allowed = properties.platform().allowedMatchers();
        this.problemWriter = problemWriter;
        this.headersWriter = headersWriter;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String host = host(request);
        String path = request.getPath().pathWithinApplication().value();
        if (platformHost.equals(host)) {
            if (!platformAllowed(exchange)) {
                return notFound(exchange);
            }
            if (under(path, "/api") && !under(path, PLATFORM_API)) {
                return notFound(exchange);
            }
        } else if (intakeHost.equals(host)) {
            if (!under(path, INTAKE_API) && (under(path, "/api") || !isGetOrHead(request))) {
                return notFound(exchange);
            }
            return chain.filter(exchange.mutate()
                    .request(r -> r.headers(h -> {
                        h.remove(HttpHeaders.AUTHORIZATION);
                        h.remove(ClientHeaderStripFilter.ORG_ID);
                    }))
                    .build());
        } else if (appHost.equals(host) && (under(path, PLATFORM_API) || under(path, INTAKE_API))) {
            return notFound(exchange);
        }
        return chain.filter(exchange);
    }

    /** Strict: no address or an invalid X-Forwarded-For entry is never allowed. */
    private boolean platformAllowed(ServerWebExchange exchange) {
        return ClientAddress.of(exchange).visitor()
                .map(ip -> allowed.stream().anyMatch(m -> m.matches(ip)))
                .orElse(false);
    }

    /** Host header without port, lower case; empty when missing. */
    static String host(ServerHttpRequest request) {
        InetSocketAddress hostHeader = request.getHeaders().getHost();
        String host = hostHeader != null ? hostHeader.getHostString() : request.getURI().getHost();
        return host == null ? "" : host.toLowerCase(Locale.ROOT);
    }

    private static boolean isGetOrHead(ServerHttpRequest request) {
        return HttpMethod.GET.equals(request.getMethod()) || HttpMethod.HEAD.equals(request.getMethod());
    }

    static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private Mono<Void> notFound(ServerWebExchange exchange) {
        return headersWriter.writeHttpHeaders(exchange)
                .then(problemWriter.write(exchange, HttpStatus.NOT_FOUND, CommonErrorCodes.NOT_FOUND));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
