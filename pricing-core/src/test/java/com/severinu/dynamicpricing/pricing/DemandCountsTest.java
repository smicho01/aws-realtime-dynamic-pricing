package com.severinu.dynamicpricing.pricing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class DemandCountsTest {

    @ParameterizedTest(name = "{0} views, {1} carts, {2} orders score {3}")
    @CsvSource({
            "0, 0, 0, 0",
            "1, 0, 0, 1",
            "0, 1, 0, 3",
            "0, 0, 1, 10",
            "100, 8, 2, 144"
    })
    void weighsEventsByIntentToBuy(long views, long carts, long orders, long expectedScore) {
        assertThat(new DemandCounts(views, carts, orders).score()).isEqualTo(expectedScore);
        assertThat(new DemandCounts(views, carts, orders).orderScore()).isEqualTo(10 * orders);
    }

    @Test
    void addsCountsOfTwoPeriods() {
        DemandCounts total = new DemandCounts(10, 2, 1).plus(new DemandCounts(5, 1, 0));

        assertThat(total).isEqualTo(new DemandCounts(15, 3, 1));
    }

    @Test
    void noneHasZeroScore() {
        assertThat(DemandCounts.NONE.score()).isZero();
        assertThat(DemandCounts.NONE.orderScore()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"-1, 0, 0", "0, -1, 0", "0, 0, -1"})
    void rejectsNegativeCounts(long views, long carts, long orders) {
        assertThatIllegalArgumentException().isThrownBy(() -> new DemandCounts(views, carts, orders));
    }
}