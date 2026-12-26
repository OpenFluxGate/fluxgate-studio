package org.fluxgate.studio.mcp.security;

import java.util.Base64;
import java.util.stream.Stream;

/**
 * Knows the one spelling in which a token is issued. It has three parts in the alphabet for
 * addresses, without padding and with zeros in the unused bits. The token library reads other
 * spellings of the same token as well. Exchanged tokens are kept by the text of the token, so each
 * other spelling would cause one more exchange.
 */
final class CanonicalToken {

  private CanonicalToken() {}

  static boolean matches(String token) {
    String[] parts = token.split("\\.", -1);
    return parts.length == 3 && Stream.of(parts).allMatch(CanonicalToken::isCanonical);
  }

  private static boolean isCanonical(String part) {
    try {
      byte[] bytes = Base64.getUrlDecoder().decode(part);
      return part.equals(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
