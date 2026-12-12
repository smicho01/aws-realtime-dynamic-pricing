package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.PricingRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvironmentPricingRulesTest {

    @Test
    void usesTheDefaultsWithoutVariables() {
        assertThat(EnvironmentPricingRules.read(name -> null)).isEqualTo(PricingRules.defaults());
    }

    @Test
    void treatsBlankVariablesAsNotSet() {
        PricingRules rules = EnvironmentPricingRules.read(Map.of(
                EnvironmentPricingRules.COOLDOWN_MINUTES, " ",
                EnvironmentPricingRules.MAX_STEP_PERCENT, "")::get);

        assertThat(rules).isEqualTo(PricingRules.defaults());
    }

    @Test
    void readsTheDemoValues() {
        PricingRules rules = EnvironmentPricingRules.read(Map.of(
                EnvironmentPricingRules.COOLDOWN_MINUTES, "1",
                EnvironmentPricingRules.MAX_STEP_PERCENT, "10")::get);

        assertThat(rules.cooldown()).isEqualTo(Duration.ofMinutes(1));
        assertThat(rules.maxStepRatio()).isEqualByComparingTo("0.10");
        assertThat(rules.floorRatio()).isEqualTo(PricingRules.defaults().floorRatio());
        assertThat(rules.ceilingRatio()).isEqualTo(PricingRules.defaults().ceilingRatio());
        assertThat(rules.elasticity()).isEqualTo(PricingRules.defaults().elasticity());
    }

    @Test
    void allowsNoCooldownAtAll() {
        PricingRules rules = EnvironmentPricingRules.read(Map.of(EnvironmentPricingRules.COOLDOWN_MINUTES, "0")::get);

        assertThat(rules.cooldown()).isZero();
    }

    @ParameterizedTest
    @CsvSource({
            "PRICING_COOLDOWN_MINUTES, -1, between 0 and 60",
            "PRICING_COOLDOWN_MINUTES, 61, between 0 and 60",
            "PRICING_MAX_STEP_PERCENT, 0, between 1 and 30",
            "PRICING_MAX_STEP_PERCENT, 31, between 1 and 30",
            "PRICING_MAX_STEP_PERCENT, 7.5, whole number",
            "PRICING_COOLDOWN_MINUTES, ten, whole number"
    })
    void rejectsValuesOutsideTheSafeRange(String name, String value, String message) {
        assertThatThrownBy(() -> EnvironmentPricingRules.read(Map.of(name, value)::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(name)
                .hasMessageContaining(message);
    }
}