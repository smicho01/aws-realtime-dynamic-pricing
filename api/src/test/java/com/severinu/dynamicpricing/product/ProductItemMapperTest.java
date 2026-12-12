package com.severinu.dynamicpricing.product;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductItemMapperTest {

    @Test
    void mapsAllAttributesAndScalesPricesToTwoDecimals() {
        Product product = ProductItemMapper.toProduct(validItem());

        assertThat(product.productId()).isEqualTo("p-003");
        assertThat(product.name()).isEqualTo("Smartwatch");
        assertThat(product.category()).isEqualTo("electronics");
        assertThat(product.basePrice()).isEqualTo(new BigDecimal("249.00"));
        assertThat(product.currentPrice()).isEqualTo(new BigDecimal("261.45"));
        assertThat(product.stock()).isEqualTo(35);
        assertThat(product.priceUpdatedAt()).isEqualTo(Instant.parse("2026-12-08T15:58:00Z"));
        assertThat(product.demandScore()).isEqualTo(120);
        assertThat(product.scoreUpdatedAt()).isEqualTo(Instant.parse("2026-12-12T09:00:00Z"));
    }

    @Test
    void treatsAProductWithoutScoreAsQuiet() {
        Map<String, AttributeValue> item = validItem();
        item.remove("demandScore");
        item.remove("scoreUpdatedAt");

        Product product = ProductItemMapper.toProduct(item);

        assertThat(product.demandScore()).isZero();
        assertThat(product.scoreUpdatedAt()).isNull();
    }

    @Test
    void failsWithAttributeNameWhenAttributeIsMissing() {
        Map<String, AttributeValue> item = validItem();
        item.remove("currentPrice");

        assertThatThrownBy(() -> ProductItemMapper.toProduct(item))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("currentPrice");
    }

    @Test
    void failsWhenNumberIsStoredAsString() {
        Map<String, AttributeValue> item = validItem();
        item.put("stock", AttributeValue.fromS("35"));

        assertThatThrownBy(() -> ProductItemMapper.toProduct(item))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stock");
    }

    private static Map<String, AttributeValue> validItem() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("productId", AttributeValue.fromS("p-003"));
        item.put("name", AttributeValue.fromS("Smartwatch"));
        item.put("category", AttributeValue.fromS("electronics"));
        item.put("basePrice", AttributeValue.fromN("249"));
        item.put("currentPrice", AttributeValue.fromN("261.45"));
        item.put("stock", AttributeValue.fromN("35"));
        item.put("baselineDemand", AttributeValue.fromN("50"));
        item.put("version", AttributeValue.fromN("0"));
        item.put("priceUpdatedAt", AttributeValue.fromS("2026-12-08T15:58:00Z"));
        item.put("demandScore", AttributeValue.fromN("120"));
        item.put("scoreUpdatedAt", AttributeValue.fromS("2026-12-12T09:00:00Z"));
        return item;
    }
}