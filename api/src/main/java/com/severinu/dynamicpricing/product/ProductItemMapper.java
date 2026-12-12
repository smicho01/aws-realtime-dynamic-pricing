package com.severinu.dynamicpricing.product;

import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;

/**
 * Converts DynamoDB items of the products table into {@link Product} records.
 *
 * <p>Mapping by hand instead of with the DynamoDB Enhanced Client keeps the stored format
 * visible in one place: every attribute name and type is written here. DynamoDB sends
 * numbers as strings ({@code N}), so prices are parsed straight into {@link BigDecimal}
 * without ever passing through a {@code double}.
 *
 * <p>{@code demandScore} and {@code scoreUpdatedAt} are written by the pricing job, so a freshly
 * seeded product does not have them yet; they are optional here.
 */
final class ProductItemMapper {

    private static final int PRICE_SCALE = 2;

    private ProductItemMapper() {
    }

    static Product toProduct(Map<String, AttributeValue> item) {
        return new Product(
                string(item, "productId"),
                string(item, "name"),
                string(item, "category"),
                price(item, "basePrice"),
                price(item, "currentPrice"),
                Integer.parseInt(number(item, "stock")),
                Instant.parse(string(item, "priceUpdatedAt")),
                item.containsKey("demandScore") ? Long.parseLong(number(item, "demandScore")) : 0,
                item.containsKey("scoreUpdatedAt") ? Instant.parse(string(item, "scoreUpdatedAt")) : null
        );
    }

    private static BigDecimal price(Map<String, AttributeValue> item, String name) {
        return new BigDecimal(number(item, name)).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
    }

    private static String string(Map<String, AttributeValue> item, String name) {
        String value = attribute(item, name).s();
        if (value == null) {
            throw new IllegalStateException("Attribute '" + name + "' is not a string in item " + item);
        }
        return value;
    }

    private static String number(Map<String, AttributeValue> item, String name) {
        String value = attribute(item, name).n();
        if (value == null) {
            throw new IllegalStateException("Attribute '" + name + "' is not a number in item " + item);
        }
        return value;
    }

    private static AttributeValue attribute(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null) {
            throw new IllegalStateException("Attribute '" + name + "' is missing in item " + item);
        }
        return value;
    }
}