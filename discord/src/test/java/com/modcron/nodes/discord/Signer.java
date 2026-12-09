// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;

/** Plays Discord for the tests: an application's own key pair, and requests signed with it. */
final class Signer {
  final KeyPair pair;

  Signer() {
    try {
      pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The public key as the Developer Portal shows it: 32 bytes in hex. */
  String publicKeyHex() {
    byte[] x509 = pair.getPublic().getEncoded();
    return HexFormat.of().formatHex(Arrays.copyOfRange(x509, x509.length - 32, x509.length));
  }

  String sign(String timestamp, byte[] body) {
    try {
      Signature s = Signature.getInstance("Ed25519");
      s.initSign(pair.getPrivate());
      s.update(timestamp.getBytes(StandardCharsets.UTF_8));
      s.update(body);
      return HexFormat.of().formatHex(s.sign());
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The headers Discord sends, for a body signed at this time. */
  Map<String, String> headers(long epochSeconds, String body) {
    String ts = Long.toString(epochSeconds);
    return Map.of(
        "X-Signature-Ed25519", sign(ts, body.getBytes(StandardCharsets.UTF_8)),
        "X-Signature-Timestamp", ts,
        "Content-Type", "application/json");
  }
}
