package com.severinu.dynamicpricing.pricing;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PricingEngineTest {

    private static final Instant NOW = Instant.parse("2026-12-10T20:00:00Z");
    private static final long BASELINE = 50;

    private final PricingEngine engine = new PricingEngine(PricingRules.defaults());

    @Nested
    class TargetPrice {

        @ParameterizedTest(name = "score {0} ({1}x baseline) targets {2}")
        @CsvSource({
                "0,    0,   90.00",
                "25,   0.5, 95.00",
                "50,   1,   100.00",
                "100,  2,   110.00",
                "150,  3,   120.00",
                "200,  4,   130.00",
                "1000, 20,  130.00"
        })
        void followsDemandWithinTheBand(long score, String ratio, String expectedTarget) {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, null), demand(score), NOW);

            assertThat(decision.targetPrice()).isEqualByComparingTo(expectedTarget);
            assertThat(decision.demandRatio()).isEqualByComparingTo(ratio);
            assertThat(decision.demandScore()).isEqualTo(score);
            assertThat(decision.baselineScore()).isEqualTo(BASELINE);
        }

        @ParameterizedTest(name = "stock {0}, score {1} targets {2}")
        @CsvSource({
                "5, 100, 115.00",
                "1, 100, 115.00",
                "6, 100, 110.00",
                "5, 50,  100.00",
                "5, 25,  95.00"
        })
        void addsLowStockPremiumOnlyWhenDemandIsAboveBaseline(int stock, long score, String expectedTarget) {
            PricingDecision decision = engine.decide(product("100.00", "100.00", stock, null), demand(score), NOW);

            assertThat(decision.targetPrice()).isEqualByComparingTo(expectedTarget);
        }

        @Test
        void mentionsLowStockInTheReason() {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 3, null), demand(100), NOW);

            assertThat(decision.reason()).contains("with low stock (3 left)");
        }
    }

    @Nested
    class AnomalyGuard {

        @ParameterizedTest(name = "{0} views, {1} carts, {2} orders: {3}")
        @CsvSource({
                "100, 0,  0, HELD_ANOMALY",
                "1000, 0, 0, HELD_ANOMALY",
                "60,  20, 0, HELD_ANOMALY",
                "200, 0,  1, HELD_ANOMALY",
                "190, 0,  1, PRICE_RAISED",
                "90,  0,  1, PRICE_RAISED",
                "99,  0,  0, PRICE_RAISED",
                "120, 8,  2, PRICE_RAISED"
        })
        void holdsARiseOnHighDemandWithoutEnoughOrders(long views, long carts, long orders, DecisionOutcome expected) {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, null),
                    new DemandCounts(views, carts, orders), NOW);

            assertThat(decision.outcome()).isEqualTo(expected);
        }

        @Test
        void keepsThePriceAndExplainsWhy() {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, null),
                    new DemandCounts(400, 0, 0), NOW);

            assertThat(decision.priceChanged()).isFalse();
            assertThat(decision.newPrice()).isEqualByComparingTo("100.00");
            assertThat(decision.targetPrice()).isEqualByComparingTo("130.00");
            assertThat(decision.demandRatio()).isEqualByComparingTo("8");
            assertThat(decision.reason()).isEqualTo(
                    "Demand 8.00x baseline (score 400, baseline 50), but only 0 % of it from orders "
                            + "(400 views, 0 carts, 0 orders; at least 5 % needed): rise to target 130.00 held "
                            + "as possible fake demand, price kept at 100.00.");
        }

        @Test
        void stillLowersAPriceThatIsAboveTheTarget() {
            PricingDecision decision = engine.decide(product("100.00", "130.00", 40, null),
                    new DemandCounts(100, 0, 0), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.PRICE_LOWERED);
            assertThat(decision.newPrice()).isEqualByComparingTo("123.50");
        }

        @Test
        void holdsEvenDuringCooldownSoTheHoldIsVisible() {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, NOW.minus(Duration.ofMinutes(2))),
                    new DemandCounts(300, 0, 0), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.HELD_ANOMALY);
        }

        @Test
        void isOffWithAZeroMinimumOrderShare() {
            PricingRules defaults = PricingRules.defaults();
            PricingRules withoutGuard = new PricingRules(defaults.floorRatio(), defaults.ceilingRatio(),
                    defaults.maxStepRatio(), defaults.cooldown(), defaults.elasticity(), defaults.lowStockThreshold(),
                    defaults.lowStockPremium(), defaults.anomalyDemandRatio(), BigDecimal.ZERO);

            PricingDecision decision = new PricingEngine(withoutGuard)
                    .decide(product("100.00", "100.00", 40, null), new DemandCounts(1000, 0, 0), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.PRICE_RAISED);
        }
    }

    @Nested
    class StepLimit {

        @Test
        void raisesByAtMostTheMaxStep() {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, null), demand(100), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.PRICE_RAISED);
            assertThat(decision.priceChanged()).isTrue();
            assertThat(decision.previousPrice()).isEqualByComparingTo("100.00");
            assertThat(decision.newPrice()).isEqualByComparingTo("105.00");
            assertThat(decision.decidedAt()).isEqualTo(NOW);
            assertThat(decision.reason()).isEqualTo("Demand 2.00x baseline (score 100, baseline 50): target 110.00, "
                    + "price raised from 100.00 to 105.00 (+5.0%), limited by the max step of 5 %.");
        }

        @Test
        void lowersByAtMostTheMaxStep() {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, null), DemandCounts.NONE, NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.PRICE_LOWERED);
            assertThat(decision.newPrice()).isEqualByComparingTo("95.00");
            assertThat(decision.reason()).contains("price lowered from 100.00 to 95.00 (-5.0%)");
        }

        @Test
        void reachesTheTargetWhenItIsWithinOneStep() {
            PricingDecision decision = engine.decide(product("100.00", "128.00", 40, null), demand(1000), NOW);

            assertThat(decision.newPrice()).isEqualByComparingTo("130.00");
            assertThat(decision.reason()).endsWith("(+1.6%).");
        }

        @Test
        void neverStepsMoreThanTheMaxStepAfterRounding() {
            PricingDecision decision = engine.decide(product("100.00", "115.76", 40, null), demand(200), NOW);

            BigDecimal limit = new BigDecimal("115.76").multiply(new BigDecimal("1.05"));
            assertThat(decision.newPrice()).isEqualByComparingTo("121.54").isLessThanOrEqualTo(limit);
        }

        @Test
        void keepsThePriceWhenTheStepIsSmallerThanOneCent() {
            PricingDecision decision = engine.decide(product("0.10", "0.10", 40, null), demand(100), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.NO_CHANGE);
            assertThat(decision.priceChanged()).isFalse();
            assertThat(decision.newPrice()).isEqualByComparingTo("0.10");
            assertThat(decision.reason()).contains("smaller than one cent");
        }
    }

    @Nested
    class Band {

        @Test
        void ceilingIsRoundedDownSoItIsNeverExceeded() {
            PricingDecision decision = engine.decide(product("19.99", "25.50", 40, null), demand(1000), NOW);

            assertThat(decision.newPrice()).isEqualByComparingTo("25.98")
                    .isLessThanOrEqualTo(new BigDecimal("19.99").multiply(new BigDecimal("1.30")));
        }

        @Test
        void floorIsRoundedUpSoItIsNeverUndercut() {
            PricingDecision decision = engine.decide(product("19.99", "18.50", 40, null), DemandCounts.NONE, NOW);

            assertThat(decision.newPrice()).isEqualByComparingTo("18.00")
                    .isGreaterThanOrEqualTo(new BigDecimal("19.99").multiply(new BigDecimal("0.90")));
        }

        @Test
        void movesStraightIntoTheBandEvenWhenThatIsBiggerThanOneStep() {
            PricingDecision decision = engine.decide(product("100.00", "150.00", 40, null), demand(1000), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.PRICE_LOWERED);
            assertThat(decision.newPrice()).isEqualByComparingTo("130.00");
            assertThat(decision.reason()).contains("moved straight into the allowed band of 90-130 %");
        }

        @Test
        void keepsThePriceAtTheCeilingWhileDemandStaysHigh() {
            PricingDecision decision = engine.decide(product("100.00", "130.00", 40, null), demand(1000), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.NO_CHANGE);
            assertThat(decision.reason()).contains("price already at target 130.00");
        }
    }

    @Nested
    class Cooldown {

        @ParameterizedTest(name = "last change {0}, now {1}: {2}")
        @CsvSource({
                "2026-12-10T19:59:00Z,     2026-12-10T20:00:00Z,     COOLDOWN",
                "2026-12-10T19:51:00Z,     2026-12-10T20:00:59Z,     COOLDOWN",
                "2026-12-10T19:50:59Z,     2026-12-10T19:59:59.999Z, COOLDOWN",
                "2026-12-10T19:50:59Z,     2026-12-10T20:00:00Z,     PRICE_RAISED",
                "2026-12-10T19:50:26.538Z, 2026-12-10T20:00:26.520Z, PRICE_RAISED",
                "2026-12-10T19:40:00Z,     2026-12-10T20:00:00Z,     PRICE_RAISED"
        })
        void allowsOneChangePerCooldownCountedInClockMinutes(Instant lastChange, Instant now, DecisionOutcome expected) {
            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, lastChange), demand(100), now);

            assertThat(decision.outcome()).isEqualTo(expected);
        }

        @Test
        void allowsAChangeEveryRunWithOneMinuteCooldownDespiteSchedulerJitter() {
            PricingRules demo = new PricingRules(new BigDecimal("0.90"), new BigDecimal("1.30"), new BigDecimal("0.10"),
                    Duration.ofMinutes(1), new BigDecimal("0.10"), 5, new BigDecimal("0.05"),
                    new BigDecimal("2.0"), new BigDecimal("0.05"));
            Instant lastChange = Instant.parse("2026-12-12T11:38:26.538Z");
            Instant nextRun = Instant.parse("2026-12-12T11:39:26.531Z");

            PricingDecision decision = new PricingEngine(demo)
                    .decide(product("100.00", "100.00", 40, lastChange), demand(100), nextRun);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.PRICE_RAISED);
        }

        @Test
        void keepsPriceAndRecordsTargetDuringCooldown() {
            Instant lastChange = NOW.minus(Duration.ofMinutes(4));

            PricingDecision decision = engine.decide(product("100.00", "100.00", 40, lastChange), demand(100), NOW);

            assertThat(decision.newPrice()).isEqualByComparingTo("100.00");
            assertThat(decision.targetPrice()).isEqualByComparingTo("110.00");
            assertThat(decision.reason()).contains("next change allowed at 2026-12-10T20:06:00Z");
        }
    }

    @Nested
    class NoDecisionPossible {

        @Test
        void keepsPriceWhenOutOfStock() {
            PricingDecision decision = engine.decide(product("100.00", "104.00", 0, null), demand(1000), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.OUT_OF_STOCK);
            assertThat(decision.newPrice()).isEqualByComparingTo("104.00");
            assertThat(decision.reason()).isEqualTo("Out of stock: price kept at 104.00.");
        }

        @Test
        void keepsPriceWithoutBaseline() {
            ProductPricingState product = new ProductPricingState("p-001", new BigDecimal("100.00"),
                    new BigDecimal("100.00"), 40, 0, null);

            PricingDecision decision = engine.decide(product, demand(1000), NOW);

            assertThat(decision.outcome()).isEqualTo(DecisionOutcome.NO_BASELINE);
            assertThat(decision.demandRatio()).isEqualByComparingTo("0");
            assertThat(decision.newPrice()).isEqualByComparingTo("100.00");
        }
    }

    @Nested
    class OverTime {

        @Test
        void climbsToTheCeilingInSmallStepsAndFallsBackToTheFloor() {
            List<BigDecimal> prices = new ArrayList<>();
            ProductPricingState product = product("100.00", "100.00", 40, null);
            Instant time = NOW;

            for (int run = 0; run < 20; run++) {
                DemandCounts demand = run < 10 ? demand(4 * BASELINE) : DemandCounts.NONE;
                PricingDecision decision = engine.decide(product, demand, time);
                if (decision.priceChanged()) {
                    product = new ProductPricingState(product.productId(), product.basePrice(), decision.newPrice(),
                            product.stock(), product.baselineScore(), time);
                }
                prices.add(product.currentPrice());
                time = time.plus(Duration.ofMinutes(10));
            }

            assertThat(prices.subList(0, 7)).extracting(price -> price.setScale(2, RoundingMode.UNNECESSARY).toPlainString())
                    .containsExactly("105.00", "110.25", "115.76", "121.54", "127.61", "130.00", "130.00");
            assertThat(prices.get(19)).isEqualByComparingTo("90.00");
            for (int i = 1; i < prices.size(); i++) {
                BigDecimal previous = prices.get(i - 1);
                BigDecimal change = prices.get(i).subtract(previous).abs();
                assertThat(change).isLessThanOrEqualTo(previous.multiply(new BigDecimal("0.05")));
                assertThat(prices.get(i)).isBetween(new BigDecimal("90.00"), new BigDecimal("130.00"));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = DecisionOutcome.class, names = {"PRICE_RAISED", "PRICE_LOWERED"})
    void onlyRaisedAndLoweredChangeThePrice(DecisionOutcome outcome) {
        assertThat(outcome.changesPrice()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = DecisionOutcome.class, names = {"NO_CHANGE", "COOLDOWN", "OUT_OF_STOCK", "NO_BASELINE", "HELD_ANOMALY"})
    void otherOutcomesKeepThePrice(DecisionOutcome outcome) {
        assertThat(outcome.changesPrice()).isFalse();
    }

    private static ProductPricingState product(String basePrice, String currentPrice, int stock, Instant lastChange) {
        return new ProductPricingState("p-001", new BigDecimal(basePrice), new BigDecimal(currentPrice), stock, BASELINE, lastChange);
    }

    /**
     * Demand with the given score, half of it from orders, like real shoppers who buy: the
     * anomaly guard lets it through, so the other rules can be tested on their own.
     */
    private static DemandCounts demand(long score) {
        long orders = score / (2 * DemandCounts.ORDER_WEIGHT);
        return new DemandCounts(score - DemandCounts.ORDER_WEIGHT * orders, 0, orders);
    }
}