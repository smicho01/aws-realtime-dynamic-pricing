package com.severinu.dynamicpricing.contract;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
class OpenApiContractTest {

    private static final Path PUBLISHED_CONTRACT = Path.of("../docs/api/openapi.yaml");

    @Autowired
    private MockMvcTester mvc;

    @Test
    void publishedContractMatchesTheCode() throws IOException {
        String generated = mvc.get().uri("/v3/api-docs.yaml").exchange()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);

        if (Boolean.getBoolean("updateContract")) {
            Files.createDirectories(PUBLISHED_CONTRACT.getParent());
            Files.writeString(PUBLISHED_CONTRACT, generated);
        }

        assertThat(PUBLISHED_CONTRACT).exists();
        assertThat(Files.readString(PUBLISHED_CONTRACT))
                .as("docs/api/openapi.yaml differs from the API. Review the change, then run "
                        + "./mvnw -pl api test -Dtest=OpenApiContractTest -DupdateContract=true")
                .isEqualTo(generated);
    }
}
