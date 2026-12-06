package com.cloudvault.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Symmetric (HS256) signing and verification of access tokens. */
@Configuration
public class JwtConfig {

  public static final int MINIMUM_SECRET_BYTES = 32;

  @Bean
  public SecretKey jwtSecretKey(CloudVaultProperties properties) {
    byte[] keyBytes = properties.security().jwt().secret().getBytes(StandardCharsets.UTF_8);
    if (keyBytes.length < MINIMUM_SECRET_BYTES) {
      throw new IllegalStateException(
          "cloudvault.security.jwt.secret must be at least " + MINIMUM_SECRET_BYTES
              + " bytes; set CLOUDVAULT_JWT_SECRET.");
    }
    return new SecretKeySpec(keyBytes, "HmacSHA256");
  }

  @Bean
  public JwtEncoder jwtEncoder(SecretKey secretKey) {
    return encoder(secretKey);
  }

  @Bean
  public JwtDecoder jwtDecoder(SecretKey secretKey, CloudVaultProperties properties) {
    return decoder(secretKey, properties.security().jwt().issuer());
  }

  public static JwtEncoder encoder(SecretKey secretKey) {
    OctetSequenceKey jwk = new OctetSequenceKey.Builder(secretKey)
        .algorithm(JWSAlgorithm.HS256)
        .build();
    return new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(jwk)));
  }

  public static JwtDecoder decoder(SecretKey secretKey, String issuer) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(secretKey)
        .macAlgorithm(MacAlgorithm.HS256)
        .build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
    return decoder;
  }
}
