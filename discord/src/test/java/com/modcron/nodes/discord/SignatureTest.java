// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class SignatureTest {

  /** RFC 8032, test 1: a key pair and the signature of an empty message. */
  static final String RFC_PUBLIC = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a";

  static final String RFC_SIGNATURE =
      "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b";

  @Test
  void aKnownSignatureIsValid() {
    byte[] key = HexFormat.of().parseHex(RFC_PUBLIC);
    // Discord signs the timestamp then the body; an empty timestamp and body is the RFC's empty message
    assertThat(Signature.valid(key, "", new byte[0], RFC_SIGNATURE)).isTrue();
    assertThat(Signature.valid(key, "", new byte[0], RFC_SIGNATURE.toUpperCase())).isTrue();
  }

  @Test
  void anythingChangedOrMalformedIsNotValid() {
    byte[] key = HexFormat.of().parseHex(RFC_PUBLIC);
    assertThat(Signature.valid(key, "1", new byte[0], RFC_SIGNATURE)).isFalse();
    assertThat(Signature.valid(key, "", "x".getBytes(StandardCharsets.UTF_8), RFC_SIGNATURE)).isFalse();
    assertThat(Signature.valid(key, "", new byte[0], RFC_SIGNATURE.substring(2))).isFalse();
    assertThat(Signature.valid(key, "", new byte[0], "zz" + RFC_SIGNATURE.substring(2))).isFalse();
    assertThat(Signature.valid(key, "", new byte[0], null)).isFalse();
    assertThat(Signature.valid(new byte[31], "", new byte[0], RFC_SIGNATURE)).isFalse();
    assertThat(Signature.valid(new byte[32], "", new byte[0], RFC_SIGNATURE)).isFalse(); // not a point
    assertThat(Signature.valid(key, null, new byte[0], RFC_SIGNATURE)).isFalse();
  }
}
