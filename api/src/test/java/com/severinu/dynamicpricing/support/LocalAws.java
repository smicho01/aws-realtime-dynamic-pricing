package com.severinu.dynamicpricing.support;

import org.testcontainers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kinesis.model.StreamStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * One LocalStack container for all integration tests of the module, started on first use and
 * removed by Testcontainers when the JVM ends. Tables and stream mirror infra/stack.yaml.
 *
 * <p>The image is pinned to the last LocalStack release that runs without an account: newer
 * images need an auth token, and a test suite that anyone can clone and run must not depend on
 * a secret. The credentials below are LocalStack's fixed dummy values, not AWS keys.
 *
 * <p>Services start eagerly: LocalStack installs its Kinesis emulator on first use, which can take
 * longer than an SDK call waits, so it happens during container start instead of in a test.
 */
public final class LocalAws {

    public static final String PRODUCTS_TABLE = "it-products";
    public static final String DEMAND_TABLE = "it-demand";
    public static final String PRICE_HISTORY_TABLE = "it-price-history";
    public static final String EVENTS_STREAM = "it-events";

    private static final DockerImageName IMAGE = DockerImageName.parse("localstack/localstack:4.12");

    private static final LocalStackContainer CONTAINER = startContainer();
    private static final DynamoDbClient DYNAMO_DB = createDynamoDbClient();
    private static final KinesisClient KINESIS = createKinesisClient();

    static {
        createTable(PRODUCTS_TABLE, "productId", null);
        createTable(DEMAND_TABLE, "productId", "minute");
        createTable(PRICE_HISTORY_TABLE, "productId", "changedAt");
        createStream(EVENTS_STREAM);
    }

    private LocalAws() {
    }

    public static DynamoDbClient dynamoDb() {
        return DYNAMO_DB;
    }

    public static KinesisClient kinesis() {
        return KINESIS;
    }

    public static DynamoDbClient createDynamoDbClient() {
        return DynamoDbClient.builder()
                .endpointOverride(CONTAINER.getEndpoint())
                .region(Region.of(CONTAINER.getRegion()))
                .credentialsProvider(credentials())
                .build();
    }

    public static KinesisClient createKinesisClient() {
        return KinesisClient.builder()
                .endpointOverride(CONTAINER.getEndpoint())
                .region(Region.of(CONTAINER.getRegion()))
                .credentialsProvider(credentials())
                .build();
    }

    private static StaticCredentialsProvider credentials() {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(CONTAINER.getAccessKey(), CONTAINER.getSecretKey()));
    }

    @SuppressWarnings("resource")
    private static LocalStackContainer startContainer() {
        LocalStackContainer container = new LocalStackContainer(IMAGE)
                .withServices("dynamodb", "kinesis")
                .withEnv("EAGER_SERVICE_LOADING", "1")
                .withStartupTimeout(Duration.ofMinutes(3));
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
        DYNAMO_DB.createTable(request -> request
                .tableName(tableName)
                .attributeDefinitions(attributes)
                .keySchema(keys)
                .billingMode(BillingMode.PAY_PER_REQUEST));
        DYNAMO_DB.waiter().waitUntilTableExists(request -> request.tableName(tableName));
    }

    private static AttributeDefinition stringAttribute(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }

    private static void createStream(String streamName) {
        KINESIS.createStream(request -> request.streamName(streamName).shardCount(1));
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (KINESIS.describeStreamSummary(request -> request.streamName(streamName))
                .streamDescriptionSummary().streamStatus() != StreamStatus.ACTIVE) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Stream " + streamName + " did not become active");
            }
            sleep(Duration.ofMillis(200));
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
