package com.cloudvault.config;

import com.cloudvault.identity.security.CloudVaultJwtAuthenticationConverter;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Stateless bearer-token security (ADR-001).
 *
 * <p>Everything is closed by default. Only the sign-in endpoints, the health probes, the OpenAPI
 * document and the share-link endpoints are public; every other route needs a valid access token. CSRF is disabled because the
 * API authenticates with the {@code Authorization} header rather than a cookie; the two endpoints
 * that do read a cookie are protected by {@code SameSite} and the CORS allowlist. The metrics
 * endpoint needs a token like everything else that is not listed as public.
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

  /**
   * Operational data: never anonymous. Any signed-in account may read it, which is enough for a
   * single-operator deployment; a deployment that scrapes metrics from another network should move
   * the management endpoints to their own port instead.
   */
  static final String[] METRICS_PATHS = {
      "/actuator/prometheus",
      "/actuator/metrics",
      "/actuator/metrics/**"
  };

  static final String[] PUBLIC_POST_PATHS = {
      "/api/v1/auth/register",
      "/api/v1/auth/login",
      "/api/v1/auth/refresh",
      "/api/v1/auth/logout"
  };

  /**
   * The public link surface (Phase 7): a link token is the only credential these routes need.
   * Every other {@code /api/v1/shares} route, including the literal {@code /received}, still
   * needs an access token, so that one is matched first.
   */
  static final String[] PUBLIC_SHARE_GET_PATHS = {
      "/api/v1/shares/*",
      "/api/v1/shares/*/download",
      "/api/v1/shares/*/children",
      "/api/v1/shares/*/files/*/download"
  };

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      CorsConfigurationSource corsConfigurationSource,
      CloudVaultJwtAuthenticationConverter jwtAuthenticationConverter,
      ProblemAuthenticationEntryPoint authenticationEntryPoint,
      ProblemAccessDeniedHandler accessDeniedHandler)
      throws Exception {
    http
        .csrf(AbstractHttpConfigurer::disable)
        .cors(cors -> cors.configurationSource(corsConfigurationSource))
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(requests -> requests
            .requestMatchers(HttpMethod.POST, PUBLIC_POST_PATHS).permitAll()
            .requestMatchers(HttpMethod.GET, "/api/v1/shares/received").authenticated()
            .requestMatchers(HttpMethod.GET, PUBLIC_SHARE_GET_PATHS).permitAll()
            .requestMatchers(METRICS_PATHS).authenticated()
            .requestMatchers(PUBLIC_PATHS).permitAll()
            .anyRequest().authenticated())
        .headers(headers -> headers
            // Stated here rather than left to the defaults, because a response that carries a
            // link token, a problem document or a file name must never be framed, sniffed,
            // used as a referrer or kept in a shared cache. Strict-Transport-Security stays at
            // its default: one year, subdomains included, and only ever on a request that
            // arrived over TLS.
            .contentTypeOptions(Customizer.withDefaults())
            .cacheControl(Customizer.withDefaults())
            .frameOptions(frame -> frame.deny())
            .referrerPolicy(referrer -> referrer.policy(
                ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
        .oauth2ResourceServer(oauth2 -> oauth2
            .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
            .authenticationEntryPoint(authenticationEntryPoint)
            .accessDeniedHandler(accessDeniedHandler))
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
    configuration.setAllowedHeaders(List.of(
        "Authorization", "Content-Type", "Accept", "X-Request-Id", "X-Content-SHA256"));
    configuration.setExposedHeaders(List.of("X-Request-Id", "Location"));
    configuration.setAllowCredentials(true);
    configuration.setMaxAge(3600L);

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/api/**", configuration);
    return source;
  }

  @Bean
  public PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder(12);
  }
}
