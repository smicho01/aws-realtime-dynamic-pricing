package com.severinu.dynamicpricing;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Starts the whole application context. No AWS call is made at startup, so the test
 * runs without credentials or network access.
 */
@SpringBootTest
class DynamicPricingApiApplicationTests {

    @Test
    void contextLoads() {
    }
}