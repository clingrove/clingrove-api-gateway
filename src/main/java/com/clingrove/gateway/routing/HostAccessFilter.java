package com.clingrove.gateway.routing;

import com.clingrove.gateway.error.ProblemDetailsWriter;
import com.clingrove.gateway.headers.ClientHeaderStripFilter;
import com.clingrove.gateway.headers.GatewayResponseHeadersWriter;
import com.clingrove.gateway.logging.AccessLogFilter;
import com.clingrove.platform.error.api.CommonErrorCodes;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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
 * <p>Role checks stay in {@code clingrove.access-rules} (deny by default). The client IP is the
 * TCP peer; X-Forwarded-For is used only when the peer is a configured trusted proxy. Runs after
 * the correlation ID and access log filters, so a 404 here is logged like any other.
 */
@Component
@EnableConfigurationProperties(HostRoutingProperties.class)
public class HostAccessFilter implements WebFilter, Ordered {

    /** After CorrelationIdFilter and AccessLogFilter, before Spring Security (-100). */
    public static final int ORDER = AccessLogFilter.ORDER + 1;

    static final String PLATFORM_API = "/api/v1/platform";
    static final String INTAKE_API = "/api/v1/public/intake";

    private final String appHost;
    private final String platformHost;
    private final String intakeHost;
    private final List<CidrMatcher> allowed;
    private final List<CidrMatcher> trustedProxies;
    private final ProblemDetailsWriter problemWriter;
    private final GatewayResponseHeadersWriter headersWriter;

    public HostAccessFilter(HostRoutingProperties properties, ProblemDetailsWriter problemWriter,
            GatewayResponseHeadersWriter headersWriter) {
        this.appHost = properties.hosts().app();
        this.platformHost = properties.hosts().platform();
        this.intakeHost = properties.hosts().intake();
        this.allowed = properties.platform().allowedMatchers();
        this.trustedProxies = properties.platform().trustedProxyMatchers();
        this.problemWriter = problemWriter;
        this.headersWriter = headersWriter;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String host = host(request);
        String path = request.getPath().pathWithinApplication().value();
        if (platformHost.equals(host)) {
            if (!platformAllowed(request)) {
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

    boolean platformAllowed(ServerHttpRequest request) {
        return clientAddress(request)
                .map(ip -> allowed.stream().anyMatch(m -> m.matches(ip)))
                .orElse(false);
    }

    /**
     * The TCP peer; when it is a trusted proxy, the right-most X-Forwarded-For entry that is not
     * a trusted proxy (entries further left are set by the client and are not believed).
     */
    Optional<InetAddress> clientAddress(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return Optional.empty();
        }
        InetAddress peer = remote.getAddress();
        if (!isTrustedProxy(peer)) {
            return Optional.of(peer);
        }
        List<String> forwarded = request.getHeaders().getValuesAsList("X-Forwarded-For");
        for (int i = forwarded.size() - 1; i >= 0; i--) {
            Optional<InetAddress> hop = CidrMatcher.parseLiteral(forwarded.get(i));
            if (hop.isEmpty()) {
                return Optional.empty();   // garbage in the chain: do not guess
            }
            if (!isTrustedProxy(hop.get())) {
                return hop;
            }
        }
        return Optional.of(peer);
    }

    private boolean isTrustedProxy(InetAddress address) {
        return trustedProxies.stream().anyMatch(m -> m.matches(address));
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
