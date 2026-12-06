package com.cloudvault.identity.service;

import com.cloudvault.config.CloudVaultProperties;
import com.cloudvault.identity.domain.User;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Issues short-lived access tokens. */
@Service
public class JwtService {

  private final JwtEncoder encoder;
  private final CloudVaultProperties properties;
  private final Clock clock;

  public JwtService(JwtEncoder encoder, CloudVaultProperties properties, Clock clock) {
    this.encoder = encoder;
    this.properties = properties;
    this.clock = clock;
  }

  public IssuedAccessToken issue(User user) {
    Instant now = clock.instant();
    Duration ttl = properties.security().jwt().accessTokenTtl();
    JwtClaimsSet claims = JwtClaimsSet.builder()
        .issuer(properties.security().jwt().issuer())
        .subject(user.getId().toString())
        .issuedAt(now)
        .expiresAt(now.plus(ttl))
        .id(UUID.randomUUID().toString())
        .claim("email", user.getEmail())
        .build();
    JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
    String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    return new IssuedAccessToken(token, ttl);
  }

  public record IssuedAccessToken(String token, Duration ttl) {}
}
