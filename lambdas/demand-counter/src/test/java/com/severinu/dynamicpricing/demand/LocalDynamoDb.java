package com.severinu.dynamicpricing.demand;

import org.testcontainers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.util.ArrayList;
import java.util.List;

/**
 * DynamoDB in LocalStack for the integration tests of this module, with the demand and
 * processed-events tables keyed as in infra/stack.yaml. One container per test JVM; the image
 * pin is explained in ADR 0013. The credentials are LocalStack's fixed dummy values.
 */
final class LocalDynamoDb {

    static final String DEMAND_TABLE = "it-demand";
    static final String PROCESSED_EVENTS_TABLE = "it-processed-events";

    private static final LocalStackContainer CONTAINER = startContainer();
    private static final DynamoDbClient CLIENT = DynamoDbClient.builder()
            .endpointOverride(CONTAINER.getEndpoint())
            .region(Region.of(CONTAINER.getRegion()))
            .credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(CONTAINER.getAccessKey(), CONTAINER.getSecretKey())))
            .httpClient(UrlConnectionHttpClient.create())
            .build();

    static {
        createTable(DEMAND_TABLE, "productId", "minute");
        createTable(PROCESSED_EVENTS_TABLE, "eventId", null);
    }

    private LocalDynamoDb() {
    }

    static DynamoDbClient client() {
        return CLIENT;
    }

    @SuppressWarnings("resource")
    private static LocalStackContainer startContainer() {
        LocalStackContainer container = new LocalStackContainer(DockerImageName.parse("localstack/localstack:4.12"))
                .withServices("dynamodb");
        container.start();
        return container;
    }

    private static void createTable(String tableName, String partitionKey, String sortKey) {
        List<AttributeDefinition> attributes = new ArrayList<>();
        List<KeySchemaElement> keys = new ArrayList<>();
        attributes.add(stringAttribute(partitionKey));
        keys.add(KeySchemaElement.builder().attributeName(partitionKey).keyType(KeyType.HASH).build());
        if (sortKey != null) {
            attributes.add(stringAttribute(sortKey));
            keys.add(KeySchemaElement.builder().attributeName(sortKey).keyType(KeyType.RANGE).build());
        }
        CLIENT.createTable(request -> request
                .tableName(tableName)
                .attributeDefinitions(attributes)
                .keySchema(keys)
                .billingMode(BillingMode.PAY_PER_REQUEST));
        CLIENT.waiter().waitUntilTableExists(request -> request.tableName(tableName));
    }

    private static AttributeDefinition stringAttribute(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }
}
