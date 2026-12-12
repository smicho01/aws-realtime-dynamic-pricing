package com.severinu.dynamicpricing.demand;

import com.severinu.dynamicpricing.config.OpenApiConfig;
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

/**
 * Demand of one product per minute, for the live demand chart of the shop UI.
 *
 * <p>At most 120 minutes: the demand table keeps its items for 2 hours. Longer ranges come from
 * the data lake later, not from this table.
 */
@RestController
@Tag(name = "Charts", description = "Recent demand and price changes of one product")
public class DemandController {

    static final int MAX_MINUTES = 120;

    private final DemandRepository demandRepository;
    private final ProductRepository productRepository;
    private final Clock clock;

    public DemandController(DemandRepository demandRepository, ProductRepository productRepository, Clock clock) {
        this.demandRepository = demandRepository;
        this.productRepository = productRepository;
        this.clock = clock;
    }

    /**
     * Checks that the product exists first, so an unknown or mistyped id answers 404 instead of
     * a chart full of zeros.
     */
    @GetMapping("/products/{productId}/demand")
    @Operation(summary = "Get the demand of one product per minute",
            description = "Every minute of the range, oldest first, quiet minutes as zeros.")
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "400", ref = OpenApiConfig.INVALID_REQUEST)
    @ApiResponse(responseCode = "404", ref = OpenApiConfig.PRODUCT_NOT_FOUND)
    public DemandHistory getDemand(@PathVariable String productId,
                                   @Parameter(description = "How many minutes back, 1 to 120.")
                                   @RequestParam(defaultValue = "60") @Min(1) @Max(MAX_MINUTES) int minutes) {
        if (productRepository.findById(productId).isEmpty()) {
            throw new ProductNotFoundException(productId);
        }
        return demandRepository.lastMinutes(productId, minutes, clock.instant());
    }
}