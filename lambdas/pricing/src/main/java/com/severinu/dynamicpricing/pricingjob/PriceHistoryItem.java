package com.severinu.dynamicpricing.pricingjob;

import com.severinu.dynamicpricing.pricing.PricingDecision;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * One price change as stored in the price-history table, the source of the price chart.
 *
 * <p>Key: {@code productId} and {@code changedAt}, so one Query returns the changes of a product
 * in time order. {@code changedAt} always has three decimals ({@code 14:00:30.000Z}):
 * {@link java.time.Instant#toString()} leaves out a zero fraction, and then {@code 14:00:30Z}
 * would sort after {@code 14:00:30.123Z}, because the sort key is compared as text.
 *
 * <p>Items expire after 7 days through TTL. The table feeds the live chart; long-term history
 * belongs in the data lake, which receives the same change as a {@code price_changed} event.
 */
final class PriceHistoryItem {

    static final Duration RETENTION = Duration.ofDays(7);

    static final DateTimeFormatter CHANGED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private PriceHistoryItem() {
    }

    static Map<String, AttributeValue> from(PricingDecision decision, long productVersion) {
        long expiresAt = decision.decidedAt().plus(RETENTION).getEpochSecond();
        return Map.ofEntries(
                Map.entry("productId", AttributeValue.fromS(decision.productId())),
                Map.entry("changedAt", AttributeValue.fromS(CHANGED_AT_FORMAT.format(decision.decidedAt()))),
                Map.entry("previousPrice", AttributeValue.fromN(decision.previousPrice().toPlainString())),
                Map.entry("newPrice", AttributeValue.fromN(decision.newPrice().toPlainString())),
                Map.entry("targetPrice", AttributeValue.fromN(decision.targetPrice().toPlainString())),
                Map.entry("demandScore", AttributeValue.fromN(Long.toString(decision.demandScore()))),
                Map.entry("baselineScore", AttributeValue.fromN(Long.toString(decision.baselineScore()))),
                Map.entry("outcome", AttributeValue.fromS(decision.outcome().name())),
                Map.entry("reason", AttributeValue.fromS(decision.reason())),
                Map.entry("productVersion", AttributeValue.fromN(Long.toString(productVersion))),
                Map.entry("expiresAt", AttributeValue.fromN(Long.toString(expiresAt))));
    }
}