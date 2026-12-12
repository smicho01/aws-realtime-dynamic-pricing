package com.severinu.dynamicpricing.pricehistory;

import com.severinu.dynamicpricing.config.DynamoDbProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.paginators.QueryIterable;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PriceHistoryRepositoryTest {

    private final DynamoDbClient dynamoDb = mock(DynamoDbClient.class);
    private final PriceHistoryRepository repository = new PriceHistoryRepository(dynamoDb,
            new DynamoDbProperties("eu-west-2", "products", "demand", "price-history"));

    @Test
    void readsTheChangesSinceTheStartOfTheRangeInTimeOrder() {
        given(dynamoDb.queryPaginator(any(QueryRequest.class))).willAnswer(invocation ->
                new QueryIterable(dynamoDb, invocation.getArgument(0)));
        given(dynamoDb.query(any(QueryRequest.class))).willReturn(QueryResponse.builder().items(
                change("2026-12-12T11:47:27.298Z", "276.21", "303.83"),
                change("2026-12-12T11:48:26.559Z", "303.83", "334.21")).build());

        List<PriceChange> changes = repository.changesSince("p-009", Instant.parse("2026-12-12T11:00:00Z"));

        assertThat(changes).extracting(PriceChange::changedAt)
                .containsExactly(Instant.parse("2026-12-12T11:47:27.298Z"), Instant.parse("2026-12-12T11:48:26.559Z"));
        assertThat(changes.getFirst().newPrice()).hasToString("303.83");
        assertThat(changes.getFirst().targetPrice()).hasToString("362.70");
        assertThat(changes.getFirst().demandScore()).isEqualTo(300);
        assertThat(changes.getFirst().outcome()).isEqualTo("PRICE_RAISED");

        ArgumentCaptor<QueryRequest> query = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamoDb).queryPaginator(query.capture());
        assertThat(query.getValue().tableName()).isEqualTo("price-history");
        assertThat(query.getValue().scanIndexForward()).isTrue();
        assertThat(query.getValue().expressionAttributeValues())
                .containsEntry(":productId", AttributeValue.fromS("p-009"))
                .containsEntry(":from", AttributeValue.fromS("2026-12-12T11:00:00.000Z"));
    }

    @Test
    void scalesPricesToCents() {
        given(dynamoDb.queryPaginator(any(QueryRequest.class))).willAnswer(invocation ->
                new QueryIterable(dynamoDb, invocation.getArgument(0)));
        given(dynamoDb.query(any(QueryRequest.class))).willReturn(QueryResponse.builder().items(
                change("2026-12-12T11:47:27.298Z", "100", "105")).build());

        PriceChange change = repository.changesSince("p-001", Instant.parse("2026-12-12T11:00:00Z")).getFirst();

        assertThat(change.previousPrice()).hasToString("100.00");
        assertThat(change.newPrice()).hasToString("105.00");
    }

    private static Map<String, AttributeValue> change(String changedAt, String previousPrice, String newPrice) {
        return Map.of(
                "productId", AttributeValue.fromS("p-009"),
                "changedAt", AttributeValue.fromS(changedAt),
                "previousPrice", AttributeValue.fromN(previousPrice),
                "newPrice", AttributeValue.fromN(newPrice),
                "targetPrice", AttributeValue.fromN("362.7"),
                "demandScore", AttributeValue.fromN("300"),
                "outcome", AttributeValue.fromS("PRICE_RAISED"),
                "reason", AttributeValue.fromS("Demand 8.57x baseline: price raised."));
    }
}
