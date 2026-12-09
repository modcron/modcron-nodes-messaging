// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;

/**
 * Discord's request signature: Ed25519 over the timestamp header followed by the body exactly as
 * received, made with the application's key; the public key and the signature are hex. Uses the
 * Java platform's own Ed25519, no library.
 */
final class Signature {
  private Signature() {}

  /** What an Ed25519 public key's 32 bytes are put after to make a key Java reads (X.509). */
  private static final byte[] KEY_PREFIX =
      HexFormat.of().parseHex("302a300506032b6570032100");

  /** An Ed25519 signature is 64 bytes. */
  private static final int SIGNATURE_BYTES = 64;

  /**
   * Whether the signature is Discord's for this timestamp and body.
   *
   * @param publicKey the application's public key, 32 bytes
   * @param signatureHex the signature header's value (hex); anything else is not valid
   */
  static boolean valid(byte[] publicKey, String timestamp, byte[] body, String signatureHex) {
    if (publicKey == null || publicKey.length != 32 || timestamp == null || signatureHex == null) {
      return false;
    }
    byte[] sig;
    try {
      sig = HexFormat.of().parseHex(signatureHex.strip());
    } catch (IllegalArgumentException notHex) {
      return false;
    }
    if (sig.length != SIGNATURE_BYTES) {
      return false;
    }
    try {
      byte[] encoded = new byte[KEY_PREFIX.length + 32];
      System.arraycopy(KEY_PREFIX, 0, encoded, 0, KEY_PREFIX.length);
      System.arraycopy(publicKey, 0, encoded, KEY_PREFIX.length, 32);
      PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded));
      java.security.Signature check = java.security.Signature.getInstance("Ed25519");
      check.initVerify(key);
      check.update(timestamp.getBytes(StandardCharsets.UTF_8));
      check.update(body);
      return check.verify(sig);
    } catch (GeneralSecurityException e) {
      return false;
    }
  }
}
