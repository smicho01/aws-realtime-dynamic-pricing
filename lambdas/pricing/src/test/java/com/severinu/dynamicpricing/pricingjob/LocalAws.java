package com.severinu.dynamicpricing.pricingjob;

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
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kinesis.model.StreamStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * DynamoDB and Kinesis in LocalStack for the integration tests of this module. One container per
 * test JVM; the image pin and the eager service loading are explained in ADR 0013. The
 * credentials are LocalStack's fixed dummy values.
 */
final class LocalAws {

    static final String EVENTS_STREAM = "it-events";

    private static final LocalStackContainer CONTAINER = startContainer();
    private static final DynamoDbClient DYNAMO_DB = DynamoDbClient.builder()
            .endpointOverride(CONTAINER.getEndpoint())
            .region(Region.of(CONTAINER.getRegion()))
            .credentialsProvider(credentials())
            .httpClient(UrlConnectionHttpClient.create())
            .build();
    private static final KinesisClient KINESIS = KinesisClient.builder()
            .endpointOverride(CONTAINER.getEndpoint())
            .region(Region.of(CONTAINER.getRegion()))
            .credentialsProvider(credentials())
            .httpClient(UrlConnectionHttpClient.create())
            .build();

    static {
        createStream();
    }

    private LocalAws() {
    }

    static DynamoDbClient dynamoDb() {
        return DYNAMO_DB;
    }

    static KinesisClient kinesis() {
        return KINESIS;
    }

    static void createTable(String tableName, String partitionKey, String sortKey) {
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

    private static StaticCredentialsProvider credentials() {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(CONTAINER.getAccessKey(), CONTAINER.getSecretKey()));
    }

    @SuppressWarnings("resource")
    private static LocalStackContainer startContainer() {
        LocalStackContainer container = new LocalStackContainer(DockerImageName.parse("localstack/localstack:4.12"))
                .withServices("dynamodb", "kinesis")
                .withEnv("EAGER_SERVICE_LOADING", "1")
                .withStartupTimeout(Duration.ofMinutes(3));
        container.start();
        return container;
    }

    private static AttributeDefinition stringAttribute(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }

    private static void createStream() {
        KINESIS.createStream(request -> request.streamName(EVENTS_STREAM).shardCount(1));
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (KINESIS.describeStreamSummary(request -> request.streamName(EVENTS_STREAM))
                .streamDescriptionSummary().streamStatus() != StreamStatus.ACTIVE) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Stream " + EVENTS_STREAM + " did not become active");
            }
            try {
                Thread.sleep(Duration.ofMillis(200));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }
}
