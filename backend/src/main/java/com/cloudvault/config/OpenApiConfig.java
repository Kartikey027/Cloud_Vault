package com.cloudvault.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

  public static final String BEARER_SCHEME = "bearerAuth";

  @Bean
  public OpenAPI cloudVaultOpenApi() {
    return new OpenAPI()
        .info(new Info()
            .title("CloudVault API")
            .version("v1")
            .description("Secure multi-user file storage and sharing. "
                + "Errors are RFC 9457 problem documents with a stable `code` and `requestId`."))
        .components(new Components()
            .addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("Short-lived access token obtained from /api/v1/auth/login.")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
  }
}
