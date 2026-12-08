package com.severinu.dynamicpricing.product;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Thrown when a requested product does not exist.
 *
 * <p>Extends {@link ErrorResponseException}, so Spring MVC turns it into a 404 response with an
 * RFC 9457 problem detail body ({@code application/problem+json}) without a custom handler.
 */
public class ProductNotFoundException extends ErrorResponseException {

    public ProductNotFoundException(String productId) {
        super(HttpStatus.NOT_FOUND, problemDetail(productId), null);
    }

    private static ProblemDetail problemDetail(String productId) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND, "Product '" + productId + "' does not exist.");
        problem.setTitle("Product not found");
        problem.setProperty("productId", productId);
        return problem;
    }
}