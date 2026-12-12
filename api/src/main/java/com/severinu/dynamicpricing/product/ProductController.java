package com.severinu.dynamicpricing.product;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;

/**
 * Read-only catalogue endpoints. Every customer gets the same price: nothing here depends
 * on who is asking.
 */
@RestController
@RequestMapping("/products")
public class ProductController {

    static final int MAX_TRENDING = 30;

    private static final Comparator<Product> BY_DEMAND_SCORE_DESCENDING =
            Comparator.comparingLong(Product::demandScore).reversed().thenComparing(Product::productId);

    private final ProductRepository productRepository;

    public ProductController(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @GetMapping
    public List<ProductResponse> getProducts() {
        return productRepository.findAll().stream()
                .map(ProductResponse::from)
                .toList();
    }

    /**
     * Products with demand right now, highest demand score first. The score is the one the
     * pricing job priced with in its last run, so trending and prices always agree. Products
     * without demand are left out, so a quiet shop returns an empty list.
     *
     * <p>A literal path segment wins over {@code /{productId}} in Spring MVC, so this mapping
     * does not clash with the single product endpoint.
     */
    @GetMapping("/trending")
    public List<ProductResponse> getTrendingProducts(
            @RequestParam(defaultValue = "10") @Min(1) @Max(MAX_TRENDING) int limit) {
        return productRepository.findAll().stream()
                .filter(product -> product.demandScore() > 0)
                .sorted(BY_DEMAND_SCORE_DESCENDING)
                .limit(limit)
                .map(ProductResponse::from)
                .toList();
    }

    @GetMapping("/{productId}")
    public ProductResponse getProduct(@PathVariable String productId) {
        return productRepository.findById(productId)
                .map(ProductResponse::from)
                .orElseThrow(() -> new ProductNotFoundException(productId));
    }
}