package com.severinu.dynamicpricing.pricehistory;

import com.severinu.dynamicpricing.config.OpenApiConfig;
import com.severinu.dynamicpricing.product.Product;
import com.severinu.dynamicpricing.product.ProductNotFoundException;
import com.severinu.dynamicpricing.product.ProductRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Price changes of one product, for the price chart of the shop UI.
 *
 * <p>At most 168 hours (7 days), the retention of the price-history table. The product is read
 * first: it answers 404 for an unknown id and adds base and current price to the response.
 */
@RestController
@Tag(name = "Charts")
public class PriceHistoryController {

    static final int MAX_HOURS = 168;

    private final PriceHistoryRepository priceHistoryRepository;
    private final ProductRepository productRepository;
    private final Clock clock;

    public PriceHistoryController(PriceHistoryRepository priceHistoryRepository,
                                  ProductRepository productRepository, Clock clock) {
        this.priceHistoryRepository = priceHistoryRepository;
        this.productRepository = productRepository;
        this.clock = clock;
    }

    @GetMapping("/products/{productId}/price-history")
    @Operation(summary = "Get the price changes of one product",
            description = "Base price, current price and the changes in the range, oldest first.")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "400", ref = OpenApiConfig.INVALID_REQUEST)
    @ApiResponse(responseCode = "404", ref = OpenApiConfig.PRODUCT_NOT_FOUND)
    public PriceHistory getPriceHistory(@PathVariable String productId,
                                        @Parameter(description = "How many hours back, 1 to 168.")
                                        @RequestParam(defaultValue = "24") @Min(1) @Max(MAX_HOURS) int hours) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new ProductNotFoundException(productId));
        Instant from = clock.instant().minus(Duration.ofHours(hours));
        return new PriceHistory(productId, product.basePrice(), product.currentPrice(), from,
                priceHistoryRepository.changesSince(productId, from));
    }
}