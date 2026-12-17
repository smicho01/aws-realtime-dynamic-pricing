package com.severinu.dynamicpricing.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Answers 429 when an API client sends more than its share (see {@link RateLimitProperties}).
 *
 * <p>Runs right after the access token was checked, so the key is the {@code client_id} claim
 * of a verified token and cannot be forged. Requests without a valid token are not counted
 * here: they get their 401 later in the chain, and the web firewall limits them per address.
 * One warning per client and minute at most, so a client that keeps hammering does not flood
 * the logs.
 */
public class ClientRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ClientRateLimitFilter.class);
    private static final long LOG_INTERVAL_MILLIS = 60_000;

    private final ClientRateLimiter limiter;
    private final Clock clock;
    private final Map<String, Long> lastWarnedAt = new ConcurrentHashMap<>();

    public ClientRateLimitFilter(ClientRateLimiter limiter, Clock clock) {
        this.limiter = limiter;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token)) {
            chain.doFilter(request, response);
            return;
        }
        String clientId = token.getToken().getClaimAsString("client_id");
        if (clientId == null) {
            clientId = token.getName();
        }
        ClientRateLimiter.Decision decision = limiter.tryAcquire(clientId);
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        warnOncePerMinute(clientId, request);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(decision.retryAfterSeconds()));
        response.setContentType("application/problem+json");
        response.getWriter().write("""
                {"type":"about:blank","title":"Too Many Requests","status":429,\
                "detail":"This client sent more requests than its limit. Retry after the number of seconds in Retry-After."}""");
    }

    private void warnOncePerMinute(String clientId, HttpServletRequest request) {
        long now = clock.millis();
        Long previous = lastWarnedAt.get(clientId);
        if (previous == null || now - previous >= LOG_INTERVAL_MILLIS) {
            lastWarnedAt.put(clientId, now);
            log.warn("Rate limit exceeded clientId={} method={} path={}", clientId, request.getMethod(),
                    request.getRequestURI());
        }
    }
}
