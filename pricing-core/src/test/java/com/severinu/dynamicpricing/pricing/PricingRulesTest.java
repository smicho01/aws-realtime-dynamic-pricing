package com.severinu.dynamicpricing.pricing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class PricingRulesTest {

    @Test
    void defaultsMatchTheBusinessRules() {
        PricingRules rules = PricingRules.defaults();

        assertThat(rules.floorRatio()).isEqualByComparingTo("0.90");
        assertThat(rules.ceilingRatio()).isEqualByComparingTo("1.30");
        assertThat(rules.maxStepRatio()).isEqualByComparingTo("0.05");
        assertThat(rules.cooldown()).isEqualTo(Duration.ofMinutes(10));
        assertThat(rules.elasticity()).isEqualByComparingTo("0.10");
        assertThat(rules.lowStockThreshold()).isEqualTo(5);
        assertThat(rules.lowStockPremium()).isEqualByComparingTo("0.05");
        assertThat(rules.anomalyDemandRatio()).isEqualByComparingTo("2.0");
        assertThat(rules.minOrderShare()).isEqualByComparingTo("0.05");
    }

    @Test
    void acceptsZeroElasticityPremiumCooldownAndThreshold() {
        PricingRules rules = new PricingRules(new BigDecimal("1"), new BigDecimal("1"), new BigDecimal("0.01"),
                Duration.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ZERO);

        assertThat(rules.cooldown()).isZero();
    }

    @ParameterizedTest(name = "floor {0}, ceiling {1}, step {2}, cooldown {3} min, elasticity {4}, threshold {5}, "
            + "premium {6}, anomaly ratio {7}, order share {8}")
    @CsvSource({
            "0,    1.30, 0.05, 10, 0.10,  5, 0.05,  2.0, 0.05",
            "1.10, 1.30, 0.05, 10, 0.10,  5, 0.05,  2.0, 0.05",
            "0.90, 0.95, 0.05, 10, 0.10,  5, 0.05,  2.0, 0.05",
            "0.90, 1.30, 0,    10, 0.10,  5, 0.05,  2.0, 0.05",
            "0.90, 1.30, 0.05, -1, 0.10,  5, 0.05,  2.0, 0.05",
            "0.90, 1.30, 0.05, 10, -0.10, 5, 0.05,  2.0, 0.05",
            "0.90, 1.30, 0.05, 10, 0.10, -1, 0.05,  2.0, 0.05",
            "0.90, 1.30, 0.05, 10, 0.10,  5, -0.05, 2.0, 0.05",
            "0.90, 1.30, 0.05, 10, 0.10,  5, 0.05,  0.9, 0.05",
            "0.90, 1.30, 0.05, 10, 0.10,  5, 0.05,  2.0, -0.01",
            "0.90, 1.30, 0.05, 10, 0.10,  5, 0.05,  2.0, 1.01"
    })
    void rejectsInvalidRules(String floor, String ceiling, String step, long cooldownMinutes,
                             String elasticity, int threshold, String premium, String anomalyRatio, String orderShare) {
        assertThatIllegalArgumentException().isThrownBy(() -> new PricingRules(
                new BigDecimal(floor), new BigDecimal(ceiling), new BigDecimal(step),
                Duration.ofMinutes(cooldownMinutes), new BigDecimal(elasticity), threshold, new BigDecimal(premium),
                new BigDecimal(anomalyRatio), new BigDecimal(orderShare)));
    }
}