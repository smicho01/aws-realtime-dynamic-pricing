package com.severinu.dynamicpricing.security;

import com.severinu.dynamicpricing.ratelimit.ClientRateLimitFilter;
import com.severinu.dynamicpricing.ratelimit.ClientRateLimiter;
import com.severinu.dynamicpricing.ratelimit.RateLimitProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

import java.time.Clock;

/**
 * The API as an OAuth2 resource server: every business endpoint needs a Cognito access token
 * with the right scope, sent as {@code Authorization: Bearer <token>}.
 *
 * <ul>
 *   <li>{@code GET /products/**} (catalogue, trending, demand, price history): products.read</li>
 *   <li>{@code POST /events}: events.write</li>
 *   <li>health, info and the OpenAPI document stay public; the document is switched off in pr</li>
 *   <li>everything else is denied, so a new endpoint is closed until it is listed here</li>
 * </ul>
 *
 * <p>Stateless: no session, no cookie, so no CSRF protection is needed. CORS runs before the
 * token check, so a browser preflight gets its answer without a token.
 *
 * <p>Right after the token check, each client is held to its request limit (429 above it).
 */
@Configuration
@EnableConfigurationProperties({AuthProperties.class, RateLimitProperties.class})
public class SecurityConfig {

    @Bean
    public SecurityFilterChain apiSecurity(HttpSecurity http, RateLimitProperties rateLimit,
                                           ObjectProvider<Clock> clockProvider) throws Exception {
        if (rateLimit.enabled()) {
            Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
            http.addFilterAfter(new ClientRateLimitFilter(new ClientRateLimiter(rateLimit, clock), clock),
                    BearerTokenAuthenticationFilter.class);
        }
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
                                "/swagger-ui.html", "/swagger-ui/**")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/products", "/products/**").hasAuthority(ApiScopes.PRODUCTS_READ)
                        .requestMatchers(HttpMethod.POST, "/events").hasAuthority(ApiScopes.EVENTS_WRITE)
                        .requestMatchers("/error").permitAll()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(ProblemDetailAuthHandlers.authenticationEntryPoint())
                        .accessDeniedHandler(ProblemDetailAuthHandlers.accessDeniedHandler()))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(ProblemDetailAuthHandlers.authenticationEntryPoint())
                        .accessDeniedHandler(ProblemDetailAuthHandlers.accessDeniedHandler()))
                .build();
    }

    @Bean
    public JwtDecoder jwtDecoder(AuthProperties properties) {
        return new SupplierJwtDecoder(() -> IssuerJwtDecoderFactory.create(properties));
    }
}
