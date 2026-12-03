package com.cloudsync.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Describes the API for Swagger UI ({@code /swagger-ui.html}) and the machine-readable OpenAPI
 * document ({@code /v3/api-docs}). springdoc builds the endpoint list automatically from the
 * controllers. This class only adds the title and declares the "bearerAuth" scheme, which is what
 * makes the Authorize button in Swagger UI send {@code Authorization: Bearer <token>}.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI cloudSyncOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("CloudSync API")
                        .version("v1")
                        .description("Multi-user cloud file storage. Log in with POST /api/v1/auth/login, "
                                + "press Authorize and paste the accessToken to call the protected endpoints."))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")));
    }
}
