// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.kit.Why;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** Small helpers the Email nodes share. */
final class Support {
  private Support() {}

  static final JsonNodeFactory F = JsonNodeFactory.instance;

  static final long MIB = 1024L * 1024;

  static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** Renders {{path}} in a field and trims it; null and blank give "". */
  static String text(String template, Message in) throws NodeError {
    if (blank(template)) {
      return "";
    }
    try {
      return Path.render(template, in).strip();
    } catch (IllegalArgumentException e) {
      throw new NodeError("Bad path in a field: " + Why.of(e), e);
    }
  }

  /** Renders {{path}} in a field without trimming it (the text of an email). */
  static String render(String template, Message in) throws NodeError {
    if (template == null) {
      return "";
    }
    try {
      return Path.render(template, in);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Bad path in a field: " + Why.of(e), e);
    }
  }

  /** Writes a result at the result path ({@code fallback} when none is set). */
  static Message write(Message in, String resultPath, String fallback, JsonNode result)
      throws NodeError {
    try {
      return Path.parse(blank(resultPath) ? fallback : resultPath.strip()).write(in, result);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Cannot write the result: " + Why.of(e), e);
    }
  }

  /** Checks a result path field: a valid path under payload. */
  static void checkResultPath(String resultPath, List<Problem> problems) {
    if (blank(resultPath)) {
      return;
    }
    if (!Path.isValid(resultPath.strip())) {
      problems.add(Problem.error("resultPath", "Not a valid path."));
    } else if (!Path.parse(resultPath.strip()).root().equals("payload")) {
      problems.add(Problem.error("resultPath", "The result can only be written under payload."));
    }
  }

  /** Checks the {{path}}s in a field. */
  static void checkTemplate(String field, String value, List<Problem> problems) {
    if (blank(value)) {
      return;
    }
    try {
      for (String p : Path.templatePaths(value)) {
        if (!Path.isValid(p)) {
          problems.add(Problem.error(field, "Not a valid path: {{" + p + "}}"));
        }
      }
    } catch (IllegalArgumentException e) {
      problems.add(Problem.error(field, Why.of(e)));
    }
  }

  /** A text cut to at most {@code chars} characters, for quoting a value in an error. */
  static String cut(String text, int chars) {
    if (text.length() <= chars) {
      return text;
    }
    int end = chars;
    if (Character.isHighSurrogate(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(0, end) + "…";
  }

  /** "1 email", "2 emails". */
  static String count(long n, String one) {
    return n + " " + one + (n == 1 ? "" : "s");
  }

  /** Bytes in words, such as "512 bytes", "40 KiB", "8 MiB" or "8.5 MiB". */
  static String size(long bytes) {
    if (bytes < 1024) {
      return bytes + (bytes == 1 ? " byte" : " bytes");
    }
    if (bytes < MIB) {
      return (bytes + 1023) / 1024 + " KiB";
    }
    double m = bytes / (double) MIB;
    return (m == Math.rint(m)
            ? String.valueOf((long) m)
            : String.format(Locale.ROOT, "%.1f", m))
        + " MiB";
  }

  /** The secret {@link #keyed} uses, made when this plugin is loaded. */
  private static final byte[] KEY_SALT = new byte[32];

  static {
    new SecureRandom().nextBytes(KEY_SALT);
  }

  /**
   * An HMAC-SHA256 of the parts, each length-prefixed, with a secret made when the plugin is
   * loaded: stable while the plugin runs, and no hash of a password that a guess could be tested
   * against.
   */
  static String keyed(String... parts) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(KEY_SALT, "HmacSHA256"));
      for (String p : parts) {
        byte[] b = (p == null ? "\u0000null" : p).getBytes(StandardCharsets.UTF_8);
        mac.update(ByteBuffer.allocate(4).putInt(b.length).array());
        mac.update(b);
      }
      return HexFormat.of().formatHex(mac.doFinal());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
