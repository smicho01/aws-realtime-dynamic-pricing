package com.severinu.dynamicpricing.demand;

import java.util.List;

/**
 * Demand of one product over the last minutes, oldest first, one entry per minute.
 *
 * @param productId product id
 * @param minutes   every minute of the range, also the quiet ones, so a chart needs no gap filling
 */
public record DemandHistory(String productId, List<DemandMinute> minutes) {
}
