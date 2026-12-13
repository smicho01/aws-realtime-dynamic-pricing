package com.severinu.dynamicpricing.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Describes the API as an OpenAPI document, the contract a shop integrates against.
 *
 * <p>springdoc builds the paths and schemas from the controllers and records; this class adds
 * what it cannot know: the contract version and the two error responses every endpoint shares.
 * The contract version is not the application version: it changes only when the contract
 * changes, the major number only when a change breaks existing clients.
 *
 * <p>The server is "/" so Swagger UI calls the same host that served the document, whether
 * that is localhost or the EC2 instance.
 *
 * <p>Every operation needs a bearer access token (scheme {@code bearerAuth}). The token URL
 * differs per environment, so the document names the scopes instead of an OAuth2 flow.
 */
@Configuration
public class OpenApiConfig {

    public static final String PRODUCT_NOT_FOUND = "#/components/responses/ProductNotFound";
    public static final String INVALID_REQUEST = "#/components/responses/InvalidRequest";

    static final String CONTRACT_VERSION = "2.0";

    private static final String BEARER_AUTH = "bearerAuth";

    private static final String PROBLEM_JSON = "application/problem+json";

    @Bean
    public OpenAPI dynamicPricingOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Dynamic Pricing API")
                        .version(CONTRACT_VERSION)
                        .description("""
                                Shopper events in, demand-based prices out. A shop sends view, cart and \
                                order events to POST /events and reads prices from /products. Prices \
                                change at most once a minute, so reading them every minute or on page \
                                load is enough.

                                Every request needs an OAuth2 access token from the environment's \
                                Cognito token endpoint (client credentials grant), sent as \
                                `Authorization: Bearer <token>`. Scopes: \
                                `dynamic-pricing-api/products.read` for GET /products/**, \
                                `dynamic-pricing-api/events.write` for POST /events. A token is valid \
                                for an hour: fetch it once and reuse it. See docs/integration.md in \
                                the repository."""))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH))
                .servers(List.of(new Server().url("/").description("The API that served this document")))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Cognito access token (client credentials grant)."))
                        .addSchemas("Problem", problemSchema())
                        .addResponses("ProductNotFound", problemResponse("The product does not exist."))
                        .addResponses("InvalidRequest", problemResponse(
                                "The request is invalid, for example a parameter out of range. Nothing was done.")));
    }

    private static Schema<?> problemSchema() {
        return new ObjectSchema()
                .description("Error details as defined by RFC 9457.")
                .addProperty("type", new StringSchema().example("about:blank"))
                .addProperty("title", new StringSchema().example("Product not found"))
                .addProperty("status", new IntegerSchema().example(404))
                .addProperty("detail", new StringSchema().example("Product 'p-999' does not exist."))
                .addProperty("instance", new StringSchema().example("/products/p-999"));
    }

    private static ApiResponse problemResponse(String description) {
        return new ApiResponse()
                .description(description)
                .content(new Content().addMediaType(PROBLEM_JSON,
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/Problem"))));
    }
}
