package com.severinu.dynamicpricing.event;

import com.severinu.dynamicpricing.security.ApiScopes;
import com.severinu.dynamicpricing.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@WebMvcTest(EventController.class)
@Import({EventControllerTest.FixedClockConfig.class, SecurityConfig.class})
@WithMockUser(authorities = ApiScopes.EVENTS_WRITE)
class EventControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-09T17:00:00Z");

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ShopperEventPublisher publisher;

    @Test
    void acceptsValidBatchAndAddsServerFields() {
        given(publisher.publishAll(anyList())).willReturn(new BatchPublishResult(2, 2, 0, 0));

        var response = post("[" + event("view", "p-001") + "," + event("cart", "p-002") + "]");

        assertThat(response).hasStatus(HttpStatus.ACCEPTED);
        assertThat(response).bodyJson().extractingPath("$.succeeded").isEqualTo(2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ShopperEventRecord>> captor = ArgumentCaptor.forClass(List.class);
        verify(publisher).publishAll(captor.capture());
        List<ShopperEventRecord> records = captor.getValue();
        assertThat(records).hasSize(2);
        assertThat(records.getFirst().type()).isEqualTo(EventType.VIEW);
        assertThat(records.get(1).type()).isEqualTo(EventType.CART);
        assertThat(records).allSatisfy(record -> {
            assertThat(record.schemaVersion()).isEqualTo(1);
            assertThat(record.receivedAt()).isEqualTo(NOW);
        });
    }

    @Test
    void returns503WhenSomeEventsWereNotPublished() {
        given(publisher.publishAll(anyList())).willReturn(new BatchPublishResult(1, 0, 1, 8));

        var response = post("[" + event("order", "p-001") + "]");

        assertThat(response).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response).bodyJson().extractingPath("$.failed").isEqualTo(1);
    }

    @Test
    void rejectsUnknownEventType() {
        var response = post("[" + event("wishlist", "p-001") + "]");

        assertThat(response).hasStatus(HttpStatus.BAD_REQUEST);
        verify(publisher, never()).publishAll(anyList());
    }

    @Test
    void rejectsEventWithoutProductId() {
        var response = post("[" + event("view", "") + "]");

        assertThat(response).hasStatus(HttpStatus.BAD_REQUEST);
        verify(publisher, never()).publishAll(anyList());
    }

    @Test
    void rejectsEmptyBatch() {
        var response = post("[]");

        assertThat(response).hasStatus(HttpStatus.BAD_REQUEST);
        verify(publisher, never()).publishAll(anyList());
    }

    @Test
    void rejectsBatchAboveLimit() {
        String events = IntStream.rangeClosed(1, EventController.MAX_EVENTS_PER_REQUEST + 1)
                .mapToObj(i -> event("view", "p-001"))
                .collect(Collectors.joining(",", "[", "]"));

        var response = post(events);

        assertThat(response).hasStatus(HttpStatus.BAD_REQUEST);
        verify(publisher, never()).publishAll(anyList());
    }

    /**
     * Sends the request once. {@code exchange()} matters: asserting on the request builder
     * itself would perform the request again for every assertion.
     */
    private MvcTestResult post(String body) {
        return mvc.post().uri("/events").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String event(String type, String productId) {
        return """
                {"eventId": "%s", "type": "%s", "productId": "%s", "sessionId": "s-42", "occurredAt": "2026-12-09T16:59:58Z"}
                """.formatted(UUID.randomUUID(), type, productId);
    }
}
