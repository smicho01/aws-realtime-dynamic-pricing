package com.severinu.dynamicpricing.pricingjob;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

import java.time.Instant;
import java.util.Map;

import static com.severinu.dynamicpricing.pricingjob.PricingJobTest.product;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class ProductCatalogTest {

    private final DynamoDbClient dynamoDb = mock(DynamoDbClient.class);
    private final ProductCatalog catalog = new ProductCatalog(dynamoDb, "products", "price-history");

    @Test
    void readsEveryPageOfTheTable() {
        Map<String, AttributeValue> lastKey = Map.of("productId", AttributeValue.fromS("p-001"));
        given(dynamoDb.scan(any(ScanRequest.class))).willReturn(
                ScanResponse.builder().items(product("p-001", "100.00", 5, 50, 0)).lastEvaluatedKey(lastKey).build(),
                ScanResponse.builder().items(product("p-002", "100.00", 5, 50, 0)).build());

        assertThat(catalog.loadAll()).extracting(PricedProduct::productId).containsExactly("p-001", "p-002");

        ArgumentCaptor<ScanRequest> scans = ArgumentCaptor.forClass(ScanRequest.class);
        verify(dynamoDb, times(2)).scan(scans.capture());
        assertThat(scans.getAllValues().get(0).exclusiveStartKey()).isEmpty();
        assertThat(scans.getAllValues().get(1).exclusiveStartKey()).isEqualTo(lastKey);
        assertThat(scans.getAllValues().get(0).projectionExpression()).contains("#stock", "#version", "#demandScore");
        assertThat(scans.getAllValues().get(0).expressionAttributeNames()).containsEntry("#stock", "stock");
    }

    @Test
    void mapsTheSeededItem() {
        Map<String, AttributeValue> item = product("p-005", "119", 35, 50, 0);
        item.put("basePrice", AttributeValue.fromN("119"));

        PricedProduct product = ProductCatalog.toProduct(item);

        assertThat(product.version()).isZero();
        assertThat(product.state().basePrice()).hasToString("119.00");
        assertThat(product.state().currentPrice()).hasToString("119.00");
        assertThat(product.state().stock()).isEqualTo(35);
        assertThat(product.state().baselineScore()).isEqualTo(50);
        assertThat(product.state().lastPriceChange()).isEmpty();
        assertThat(product.demandScore()).isNull();
        assertThat(product.scoreChanged(0)).isTrue();
    }

    @Test
    void mapsTheStoredDemandScore() {
        Map<String, AttributeValue> item = product("p-005", "105.00", 35, 50, 4);
        item.put("demandScore", AttributeValue.fromN("120"));

        PricedProduct product = ProductCatalog.toProduct(item);

        assertThat(product.demandScore()).isEqualTo(120);
        assertThat(product.scoreChanged(120)).isFalse();
        assertThat(product.scoreChanged(121)).isTrue();
    }

    @Test
    void mapsTheLastPriceChange() {
        Map<String, AttributeValue> item = product("p-005", "105.00", 35, 50, 4);
        item.put("lastPriceChangeAt", AttributeValue.fromS("2026-12-10T13:55:00Z"));

        assertThat(ProductCatalog.toProduct(item).state().lastPriceChange())
                .contains(Instant.parse("2026-12-10T13:55:00Z"));
    }
}
