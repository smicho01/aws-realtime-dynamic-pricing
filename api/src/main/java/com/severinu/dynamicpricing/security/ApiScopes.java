package com.severinu.dynamicpricing.security;

/**
 * OAuth2 scopes of the API, as defined by the Cognito resource server {@code dynamic-pricing-api}
 * in infra/stack.yaml. Spring Security turns every scope of the token into an authority with
 * the {@code SCOPE_} prefix.
 */
public final class ApiScopes {

    public static final String RESOURCE_SERVER = "dynamic-pricing-api";

    public static final String PRODUCTS_READ = "SCOPE_" + RESOURCE_SERVER + "/products.read";
    public static final String EVENTS_WRITE = "SCOPE_" + RESOURCE_SERVER + "/events.write";
    public static final String PRODUCTS_WRITE = "SCOPE_" + RESOURCE_SERVER + "/products.write";

    private ApiScopes() {
    }
}
