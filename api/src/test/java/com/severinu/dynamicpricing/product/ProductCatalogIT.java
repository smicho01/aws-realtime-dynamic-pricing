package com.severinu.dynamicpricing.product;

import com.jayway.jsonpath.JsonPath;
import com.severinu.dynamicpricing.support.ApiIntegrationTest;
import com.severinu.dynamicpricing.support.LocalAws;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.severinu.dynamicpricing.support.TestTokenIssuer.PRODUCTS_READ;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Prices out: the catalogue, trending list and price history read from real DynamoDB tables,
 * with items stored in the format the pricing job and the seed script write.
 */
class ProductCatalogIT extends ApiIntegrationTest {

    private static final DateTimeFormatter CHANGED_AT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final Instant NOW = Instant.now();

    @BeforeAll
    static void seedCatalogueAndHistory() {
        putProduct("p-003", "Smartwatch", "249", "271.5", 90);
        putProduct("p-001", "Wireless Headphones", "199.99", "199.99", 40);
        putProduct("p-002", "Bluetooth Speaker", "59.99", "59.99", null);

        putPriceChange("p-003", NOW.minus(Duration.ofHours(30)), "249", "254", "outside the range");
        putPriceChange("p-003", NOW.minus(Duration.ofHours(2)), "254", "262.4", "older change");
        putPriceChange("p-003", NOW.minus(Duration.ofMinutes(30)), "262.4", "271.5", "newer change");
    }

    @Test
    void listsTheCatalogueSortedByIdWithPricesInCents() {
        HttpResponse<String> response = get("/products", TOKENS.accessToken(PRODUCTS_READ));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(strings(response, "$[*].productId")).containsExactly("p-001", "p-002", "p-003");
        assertThat(response.body()).contains("\"currentPrice\":271.50", "\"basePrice\":249.00");
    }

    @Test
    void readsOneProduct() {
        HttpResponse<String> response = get("/products/p-001", TOKENS.accessToken(PRODUCTS_READ));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat((String) JsonPath.read(response.body(), "$.name")).isEqualTo("Wireless Headphones");
        assertThat((Integer) JsonPath.read(response.body(), "$.demandScore")).isEqualTo(40);
    }

    @Test
    void unknownProductIsAProblemDetail404() {
        HttpResponse<String> response = get("/products/p-999", TOKENS.accessToken(PRODUCTS_READ));

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    }

    @Test
    void trendingListsOnlyProductsWithDemandHighestFirst() {
        HttpResponse<String> response = get("/products/trending?limit=5", TOKENS.accessToken(PRODUCTS_READ));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(strings(response, "$[*].productId")).containsExactly("p-003", "p-001");
    }

    @Test
    void priceHistoryReturnsTheChangesInTheRangeOldestFirst() {
        HttpResponse<String> response = get("/products/p-003/price-history?hours=24", TOKENS.accessToken(PRODUCTS_READ));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(strings(response, "$.changes[*].reason")).containsExactly("older change", "newer change");
        assertThat(response.body()).contains("\"newPrice\":271.50", "\"currentPrice\":271.50");
    }

    private static List<String> strings(HttpResponse<String> response, String path) {
        return JsonPath.read(response.body(), path);
    }

    private static void putProduct(String productId, String name, String basePrice, String currentPrice,
                                   Integer demandScore) {
        Map<String, AttributeValue> item = new HashMap<>(Map.of(
                "productId", AttributeValue.fromS(productId),
                "name", AttributeValue.fromS(name),
                "category", AttributeValue.fromS("electronics"),
                "basePrice", AttributeValue.fromN(basePrice),
                "currentPrice", AttributeValue.fromN(currentPrice),
                "stock", AttributeValue.fromN("25"),
                "priceUpdatedAt", AttributeValue.fromS(NOW.minus(Duration.ofMinutes(30)).toString())));
        if (demandScore != null) {
            item.put("demandScore", AttributeValue.fromN(demandScore.toString()));
            item.put("scoreUpdatedAt", AttributeValue.fromS(NOW.toString()));
        }
        LocalAws.dynamoDb().putItem(request -> request.tableName(LocalAws.PRODUCTS_TABLE).item(item));
    }

    private static void putPriceChange(String productId, Instant changedAt, String previousPrice, String newPrice,
                                       String reason) {
        LocalAws.dynamoDb().putItem(request -> request.tableName(LocalAws.PRICE_HISTORY_TABLE).item(Map.of(
                "productId", AttributeValue.fromS(productId),
                "changedAt", AttributeValue.fromS(CHANGED_AT.format(changedAt)),
                "previousPrice", AttributeValue.fromN(previousPrice),
                "newPrice", AttributeValue.fromN(newPrice),
                "targetPrice", AttributeValue.fromN(newPrice),
                "demandScore", AttributeValue.fromN("90"),
                "outcome", AttributeValue.fromS("PRICE_RAISED"),
                "reason", AttributeValue.fromS(reason))));
    }
}
