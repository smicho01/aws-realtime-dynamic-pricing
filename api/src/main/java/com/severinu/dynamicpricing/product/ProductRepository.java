package com.severinu.dynamicpricing.product;

import com.severinu.dynamicpricing.config.DynamoDbProperties;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads products from the DynamoDB products table.
 *
 * <p>{@link #findAll()} uses a Scan, which reads the whole table. That is the right tool for a
 * catalogue of about 30 items and the wrong one for millions; a large catalogue would need
 * paging in the API or a query by category on a secondary index.
 */
@Repository
public class ProductRepository {

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public ProductRepository(DynamoDbClient dynamoDb, DynamoDbProperties properties) {
        this.dynamoDb = dynamoDb;
        this.tableName = properties.productsTable();
    }

    /**
     * Returns all products sorted by id. The paginator follows LastEvaluatedKey, because a
     * single Scan call returns at most 1 MB of data.
     */
    public List<Product> findAll() {
        return dynamoDb.scanPaginator(ScanRequest.builder().tableName(tableName).build())
                .items()
                .stream()
                .map(ProductItemMapper::toProduct)
                .sorted(Comparator.comparing(Product::productId))
                .toList();
    }

    public Optional<Product> findById(String productId) {
        var response = dynamoDb.getItem(GetItemRequest.builder()
                .tableName(tableName)
                .key(Map.of("productId", AttributeValue.fromS(productId)))
                .build());
        return response.hasItem()
                ? Optional.of(ProductItemMapper.toProduct(response.item()))
                : Optional.empty();
    }
}