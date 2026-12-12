package com.severinu.dynamicpricing.demand;

import com.severinu.dynamicpricing.config.DynamoDbProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.paginators.QueryIterable;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DemandRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-12T11:48:26.538Z");

    private final DynamoDbClient dynamoDb = mock(DynamoDbClient.class);
    private final DemandRepository repository =
            new DemandRepository(dynamoDb, new DynamoDbProperties("eu-west-2", "products", "demand", "price-history"));

    @Test
    void readsTheRangeUpToTheCurrentMinuteAndFillsQuietMinutesWithZeros() {
        givenItems(
                Map.of("minute", AttributeValue.fromS("2026-12-12T11:45"),
                        "views", AttributeValue.fromN("40"), "carts", AttributeValue.fromN("2")),
                Map.of("minute", AttributeValue.fromS("2026-12-12T11:48"),
                        "views", AttributeValue.fromN("10"), "orders", AttributeValue.fromN("1")));

        DemandHistory history = repository.lastMinutes("p-005", 5, NOW);

        assertThat(history.productId()).isEqualTo("p-005");
        assertThat(history.minutes()).extracting(minute -> minute.minute().toString())
                .containsExactly("2026-12-12T11:44:00Z", "2026-12-12T11:45:00Z", "2026-12-12T11:46:00Z",
                        "2026-12-12T11:47:00Z", "2026-12-12T11:48:00Z");
        assertThat(history.minutes()).extracting(DemandMinute::score).containsExactly(0L, 46L, 0L, 0L, 20L);
        assertThat(history.minutes().get(1)).isEqualTo(
                new DemandMinute(Instant.parse("2026-12-12T11:45:00Z"), 40, 2, 0, 46));

        ArgumentCaptor<QueryRequest> query = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamoDb).queryPaginator(query.capture());
        assertThat(query.getValue().tableName()).isEqualTo("demand");
        assertThat(query.getValue().expressionAttributeValues())
                .containsEntry(":productId", AttributeValue.fromS("p-005"))
                .containsEntry(":first", AttributeValue.fromS("2026-12-12T11:44"))
                .containsEntry(":last", AttributeValue.fromS("2026-12-12T11:48"));
        assertThat(query.getValue().expressionAttributeNames()).containsEntry("#minute", "minute");
    }

    @Test
    void returnsOnlyZerosForAQuietProduct() {
        givenItems();

        DemandHistory history = repository.lastMinutes("p-001", 60, NOW);

        assertThat(history.minutes()).hasSize(60).allSatisfy(minute -> assertThat(minute.score()).isZero());
        assertThat(history.minutes().getFirst().minute()).isEqualTo(Instant.parse("2026-12-12T10:49:00Z"));
    }

    @Test
    void usesTheWeightsOfThePricingJob() {
        assertThat(DemandMinute.of(NOW, 1, 1, 1).score()).isEqualTo(1 + 3 + 10);
    }

    @SafeVarargs
    private void givenItems(Map<String, AttributeValue>... items) {
        given(dynamoDb.queryPaginator(any(QueryRequest.class))).willAnswer(invocation ->
                new QueryIterable(dynamoDb, invocation.getArgument(0)));
        given(dynamoDb.query(any(QueryRequest.class))).willReturn(QueryResponse.builder().items(items).build());
    }
}
