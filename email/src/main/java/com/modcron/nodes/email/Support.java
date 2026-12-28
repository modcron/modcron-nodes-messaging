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

  /**
   * Why the mail libraries this plugin carries in its lib/ folder are not the ones it is using, in
   * words; or null when they are. The server's class loader is asked first, so a copy of Jakarta
   * Mail, Angus Mail or Jakarta Activation on the server's own class path would be used in place of
   * the plugin's, of a version it was not built and tested with: refused in words, never used.
   */
  static final String OTHER_MAIL_LIBRARIES = otherMailLibraries(Support.class.getClassLoader());

  static String otherMailLibraries(ClassLoader own) {
    record Library(String name, Class<?> type) {}
    List<Library> carried =
        List.of(
            new Library("Jakarta Mail", jakarta.mail.Session.class),
            new Library("Angus Mail", org.eclipse.angus.mail.imap.IMAPStore.class),
            new Library("Jakarta Activation", jakarta.activation.DataHandler.class));
    List<String> other = new java.util.ArrayList<>();
    for (Library l : carried) {
      if (l.type().getClassLoader() != own) {
        // the file's name only (it holds the version): never the server's folders
        java.security.CodeSource from = l.type().getProtectionDomain().getCodeSource();
        String file = null;
        if (from != null && from.getLocation() != null) {
          String path = from.getLocation().getPath();
          file = path.substring(path.lastIndexOf('/', path.length() - 2) + 1);
        }
        other.add(l.name() + (file == null || file.isEmpty() ? "" : " (" + file + ")"));
      }
    }
    if (other.isEmpty()) {
      return null;
    }
    return "The Modcron server has its own copy of "
        + String.join(", ", other)
        + " on its class path, which would be used in place of the mail libraries this plugin"
        + " carries: remove that copy from the server's class path, or do without the Email nodes;"
        + " nothing was sent or read";
  }

  /** @throws NodeError in words if the plugin would not be using its own mail libraries */
  static void ownMailLibraries() throws NodeError {
    if (OTHER_MAIL_LIBRARIES != null) {
      throw new NodeError(OTHER_MAIL_LIBRARIES);
    }
  }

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

  /** Bytes in words, such as "512 bytes", "40 KB", "8 MB" or "8.5 MB". */
  static String size(long bytes) {
    if (bytes < 1024) {
      return bytes + (bytes == 1 ? " byte" : " bytes");
    }
    if (bytes < MIB) {
      return (bytes + 1023) / 1024 + " KB";
    }
    double m = bytes / (double) MIB;
    return (m == Math.rint(m)
            ? String.valueOf((long) m)
            : String.format(Locale.ROOT, "%.1f", m))
        + " MB";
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

  /** The most renamed attachments one log line spells out. */
  private static final int NAMES_SAID = 5;

  /** Renamed attachments, each {the name it had, the name it has}, as a log line says them. */
  static String renames(java.util.List<String[]> renamed) {
    return renames(renamed, "is named");
  }

  /** As {@link #renames(java.util.List)}, with other words between the two. */
  static String renames(java.util.List<String[]> renamed, String verb) {
    java.util.List<String> said = new java.util.ArrayList<>();
    for (String[] r : renamed.subList(0, Math.min(NAMES_SAID, renamed.size()))) {
      said.add("'" + cut(visible(r[0]), 60) + "' " + verb + " '" + cut(visible(r[1]), 60) + "'");
    }
    return String.join(", ", said)
        + (renamed.size() > NAMES_SAID ? " and " + (renamed.size() - NAMES_SAID) + " more" : "");
  }

  /** The text on one line, with what cannot be seen written as an escape. */
  private static String visible(String s) {
    StringBuilder b = new StringBuilder(s.length());
    s.chars().forEach(c -> {
      switch (c) {
        case '\n' -> b.append("\\n");
        case '\r' -> b.append("\\r");
        case '\t' -> b.append("\\t");
        default -> {
          if (Character.isISOControl(c) || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", c));
          else b.append((char) c);
        }
      }
    });
    return b.toString();
  }
}
