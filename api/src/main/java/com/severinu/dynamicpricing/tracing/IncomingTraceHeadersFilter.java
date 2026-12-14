package com.severinu.dynamicpricing.tracing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Hides trace context headers sent by callers, so every request starts a new trace.
 *
 * <p>The API is called by browsers and shops, not by services we trust. Honouring their
 * headers would let anyone force sampling on every request (filling the X-Ray free tier),
 * choose trace ids, or attach baggage. Runs before the tracing filter of Spring Boot.
 */
public class IncomingTraceHeadersFilter extends OncePerRequestFilter {

    static final Set<String> TRACE_HEADERS = Set.of(
            "traceparent", "tracestate", "baggage",
            "b3", "x-b3-traceid", "x-b3-spanid", "x-b3-parentspanid", "x-b3-sampled", "x-b3-flags",
            "x-amzn-trace-id");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(new WithoutTraceHeaders(request), response);
    }

    private static boolean isTraceHeader(String name) {
        return name != null && TRACE_HEADERS.contains(name.toLowerCase(Locale.ROOT));
    }

    private static final class WithoutTraceHeaders extends HttpServletRequestWrapper {

        WithoutTraceHeaders(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return isTraceHeader(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return isTraceHeader(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(Collections.list(super.getHeaderNames()).stream()
                    .filter(name -> !isTraceHeader(name))
                    .toList());
        }

        @Override
        public long getDateHeader(String name) {
            return isTraceHeader(name) ? -1 : super.getDateHeader(name);
        }

        @Override
        public int getIntHeader(String name) {
            return isTraceHeader(name) ? -1 : super.getIntHeader(name);
        }
    }
}
