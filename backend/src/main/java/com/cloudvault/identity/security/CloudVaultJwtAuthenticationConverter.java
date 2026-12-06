package com.cloudvault.identity.security;

import com.cloudvault.identity.domain.User;
import com.cloudvault.identity.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/**
 * Turns a valid access token into an authentication after re-checking the account.
 *
 * <p>Loading the user on every request means a suspended or deleted account loses access
 * immediately instead of when its 15-minute token expires. The lookup is a primary-key read and is
 * the natural place to add a short-lived cache in Phase 6.
 */
@Component
public class CloudVaultJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

  private final UserRepository users;

  public CloudVaultJwtAuthenticationConverter(UserRepository users) {
    this.users = users;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    UUID userId = parseSubject(jwt.getSubject());
    User user = users.findById(userId)
        .orElseThrow(() -> new InvalidBearerTokenException("The access token subject is no longer valid."));
    if (!user.isActive()) {
      throw new InvalidBearerTokenException("The account is not active.");
    }
    AuthenticatedUser principal = new AuthenticatedUser(user.getId(), user.getEmail(), user.getDisplayName());
    return new UsernamePasswordAuthenticationToken(
        principal, jwt, List.of(new SimpleGrantedAuthority("ROLE_USER")));
  }

  private static UUID parseSubject(String subject) {
    try {
      return UUID.fromString(subject);
    } catch (RuntimeException exception) {
      throw new InvalidBearerTokenException("The access token subject is malformed.");
    }
  }
}
