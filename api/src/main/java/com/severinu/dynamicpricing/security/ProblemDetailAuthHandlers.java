package com.severinu.dynamicpricing.security;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;

/**
 * 401 and 403 answers in the same RFC 9457 format as every other error of the API.
 *
 * <p>The standard bearer token handlers set the status and the {@code WWW-Authenticate} header
 * (RFC 6750) first; this only adds a fixed body, which never says more about a rejected token
 * than that header already does.
 */
final class ProblemDetailAuthHandlers {

    private ProblemDetailAuthHandlers() {
    }

    static AuthenticationEntryPoint authenticationEntryPoint() {
        BearerTokenAuthenticationEntryPoint standard = new BearerTokenAuthenticationEntryPoint();
        return (request, response, exception) -> {
            standard.commence(request, response, exception);
            writeProblem(response, HttpStatus.UNAUTHORIZED, "Unauthorized",
                    "A valid bearer access token is required. See docs/integration.md.");
        };
    }

    static AccessDeniedHandler accessDeniedHandler() {
        BearerTokenAccessDeniedHandler standard = new BearerTokenAccessDeniedHandler();
        return (request, response, exception) -> {
            standard.handle(request, response, exception);
            writeProblem(response, HttpStatus.FORBIDDEN, "Forbidden",
                    "The access token does not have the scope this endpoint requires.");
        };
    }

    private static void writeProblem(HttpServletResponse response, HttpStatus status, String title, String detail)
            throws IOException {
        response.setContentType("application/problem+json");
        response.getWriter().write("""
                {"type":"about:blank","title":"%s","status":%d,"detail":"%s"}"""
                .formatted(title, status.value(), detail));
    }
}
