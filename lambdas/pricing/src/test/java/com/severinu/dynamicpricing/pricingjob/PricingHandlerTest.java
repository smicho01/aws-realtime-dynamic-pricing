package com.severinu.dynamicpricing.pricingjob;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class PricingHandlerTest {

    private final PricingJob job = mock(PricingJob.class);
    private final PricingHandler handler = new PricingHandler(job);
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    @Test
    void returnsTheRunSummary() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 1, 25, 1, 1, 0, 0, 0, 4, 180));

        handler.handleRequest(emptyInput(), output, null);

        assertThat(output.toString(StandardCharsets.UTF_8))
                .contains("\"products\":30", "\"raised\":2", "\"lowered\":1", "\"durationMs\":180");
    }

    @Test
    void failsTheInvocationWhenTheRunIsIncomplete() {
        given(job.run()).willReturn(new PricingRunSummary(30, 2, 0, 25, 0, 0, 0, 1, 2, 2, 180));

        assertThatThrownBy(() -> handler.handleRequest(emptyInput(), output, null))
                .isInstanceOf(PricingRunFailedException.class)
                .hasMessage("Pricing run incomplete: 2 products failed, 1 price changes not published");
        assertThat(output.size()).isZero();
    }

    private static ByteArrayInputStream emptyInput() {
        return new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8));
    }
}
