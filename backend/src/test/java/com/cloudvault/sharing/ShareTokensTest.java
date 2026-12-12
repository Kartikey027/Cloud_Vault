package com.cloudvault.sharing;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudvault.common.Hashes;
import com.cloudvault.sharing.service.ShareTokens;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Link tokens: 256 bits of randomness, URL-safe, and only the hash is ever stored. */
class ShareTokensTest {

  @Test
  void generatesDistinctUrlSafeTokens() {
    Set<String> tokens = new HashSet<>();
    for (int attempt = 0; attempt < 500; attempt++) {
      String token = ShareTokens.generate();
      assertThat(ShareTokens.isWellFormed(token)).isTrue();
      tokens.add(token);
    }
    assertThat(tokens).hasSize(500);
  }

  @Test
  void hashesWithSha256() {
    assertThat(ShareTokens.hash("abc"))
        .isEqualTo(Hashes.sha256Hex("abc"))
        .hasSize(64)
        .matches("[0-9a-f]{64}");
  }

  @Test
  void rejectsAnythingThatCannotBeAToken() {
    assertThat(ShareTokens.isWellFormed(null)).isFalse();
    assertThat(ShareTokens.isWellFormed("")).isFalse();
    assertThat(ShareTokens.isWellFormed("short")).isFalse();
    assertThat(ShareTokens.isWellFormed("a".repeat(ShareTokens.TOKEN_LENGTH + 1))).isFalse();
    assertThat(ShareTokens.isWellFormed("+".repeat(ShareTokens.TOKEN_LENGTH))).isFalse();
    assertThat(ShareTokens.isWellFormed(" ".repeat(ShareTokens.TOKEN_LENGTH))).isFalse();
  }
}
