package com.cloudvault.config;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Phase 1 baseline: the API is closed by default. Only health probes and the OpenAPI document are
 * public; every other route requires authentication. Phase 2 replaces the deny-all rule with the
 * real authentication mechanism.
 */
@Configuration
public class SecurityConfig {

  static final String[] PUBLIC_PATHS = {
      "/actuator/health",
      "/actuator/health/**",
      "/actuator/info",
      "/v3/api-docs",
      "/v3/api-docs/**",
      "/swagger-ui.html",
      "/swagger-ui/**"
  };

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      CorsConfigurationSource corsConfigurationSource,
      ProblemAuthenticationEntryPoint authenticationEntryPoint,
      ProblemAccessDeniedHandler accessDeniedHandler)
      throws Exception {
    http
        // The API authenticates with a bearer header, not a cookie, so CSRF tokens do not apply.
        .csrf(AbstractHttpConfigurer::disable)
        .cors(cors -> cors.configurationSource(corsConfigurationSource))
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(requests -> requests
            .requestMatchers(PUBLIC_PATHS).permitAll()
            .anyRequest().denyAll())
        .exceptionHandling(exceptions -> exceptions
            .authenticationEntryPoint(authenticationEntryPoint)
            .accessDeniedHandler(accessDeniedHandler));
    return http.build();
  }

  @Bean
  public CorsConfigurationSource corsConfigurationSource(CloudVaultProperties properties) {
    List<String> allowedOrigins = properties.security().cors().allowedOrigins();
    CorsConfiguration configuration = new CorsConfiguration();
    // An empty list means same-origin only; it must never be turned into a wildcard.
    configuration.setAllowedOrigins(allowedOrigins == null ? List.of() : allowedOrigins);
    configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "X-Request-Id"));
    configuration.setExposedHeaders(List.of("X-Request-Id", "Location"));
    configuration.setAllowCredentials(true);
    configuration.setMaxAge(3600L);

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/api/**", configuration);
    return source;
  }
}
