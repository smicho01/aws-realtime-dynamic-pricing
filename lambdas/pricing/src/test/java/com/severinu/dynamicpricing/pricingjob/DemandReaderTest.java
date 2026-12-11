package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.DemandCounts;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

import java.time.Instant;
import java.util.Map;

import static com.severinu.dynamicpricing.pricingjob.PricingJobTest.minute;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DemandReaderTest {

    private final DynamoDbClient dynamoDb = mock(DynamoDbClient.class);
    private final DemandReader reader = new DemandReader(dynamoDb, "demand");

    @Test
    void readsTheCurrentMinuteAndTheFourteenBefore() {
        given(dynamoDb.query(any(QueryRequest.class))).willReturn(QueryResponse.builder().build());

        reader.demandFor("p-001", Instant.parse("2026-12-10T14:00:30Z"));

        ArgumentCaptor<QueryRequest> query = ArgumentCaptor.forClass(QueryRequest.class);
        verify(dynamoDb).query(query.capture());
        assertThat(query.getValue().tableName()).isEqualTo("demand");
        assertThat(query.getValue().expressionAttributeValues())
                .containsEntry(":productId", AttributeValue.fromS("p-001"))
                .containsEntry(":first", AttributeValue.fromS("2026-12-10T13:46"))
                .containsEntry(":last", AttributeValue.fromS("2026-12-10T14:00"));
    }

    @Test
    void sumsTheMinutesAndTreatsMissingCountersAsZero() {
        given(dynamoDb.query(any(QueryRequest.class))).willReturn(QueryResponse.builder().items(
                minute(10, 2, 1),
                Map.of("views", AttributeValue.fromN("5")),
                Map.of("orders", AttributeValue.fromN("1"))).build());

        assertThat(reader.demandFor("p-001", Instant.parse("2026-12-10T14:00:30Z")))
                .isEqualTo(new DemandCounts(15, 2, 2));
    }

    @Test
    void noItemsMeansNoDemand() {
        given(dynamoDb.query(any(QueryRequest.class))).willReturn(QueryResponse.builder().build());

        assertThat(reader.demandFor("p-001", Instant.parse("2026-12-10T14:00:30Z"))).isEqualTo(DemandCounts.NONE);
    }
}