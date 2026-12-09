// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.node.NodeError;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Email addresses from a field, read as Send Email reads them: {@code ada@example.com, Bob
 * <bob@example.com>} (commas or semicolons, or one per line), or a JSON list of addresses or of
 * {@code {address, name}} as Mail In gives them.
 */
final class Addresses {
  private Addresses() {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What an address may look like: no blanks, quotes, angle brackets or commas, one @, a dot after it. */
  private static final Pattern ADDRESS = Pattern.compile("[^\\s@<>,;\"()\\[\\]\\\\]+@[^\\s@<>,;\"()\\[\\]\\\\]+\\.[^\\s@<>,;\"()\\[\\]\\\\]+");

  /** One address with its optional name. */
  record Address(String email, String name) {
    @Override
    public String toString() {
      return name == null || name.isEmpty() ? email : name + " <" + email + ">";
    }
  }

  /**
   * The addresses in a field's text.
   *
   * @param what the field's name, for words
   */
  static List<Address> parse(String text, String what) throws NodeError {
    List<Address> out = new ArrayList<>();
    String t = text == null ? "" : text.strip();
    if (t.isEmpty()) {
      return out;
    }
    if (t.startsWith("[") || t.startsWith("{")) {
      JsonNode j;
      try {
        j = JSON.readTree(t);
      } catch (RuntimeException e) {
        throw new NodeError(what + " is neither addresses nor a JSON list of them: '" + Support.cut(t, 60) + "'");
      }
      for (JsonNode n : j.isArray() ? j : List.of(j)) {
        if (n.isString()) {
          out.addAll(parse(n.asString(), what));
        } else if (n.isObject() && n.hasNonNull("address")) {
          String name = n.path("name").isString() ? n.path("name").asString() : null;
          out.add(one(n.path("address").asString(), name, what));
        } else {
          throw new NodeError(what + " holds something that is not an address: " + Support.cut(n.toString(), 60));
        }
      }
      return out;
    }
    for (String part : split(t)) {
      out.add(fromText(part, what));
    }
    return out;
  }

  /** Splits at commas, semicolons and line breaks outside quotes and angle brackets. */
  private static List<String> split(String t) {
    List<String> parts = new ArrayList<>();
    StringBuilder cur = new StringBuilder();
    boolean quoted = false;
    boolean angle = false;
    for (int i = 0; i < t.length(); i++) {
      char c = t.charAt(i);
      if (c == '"' && !angle) {
        quoted = !quoted;
      } else if (!quoted && c == '<') {
        angle = true;
      } else if (!quoted && c == '>') {
        angle = false;
      }
      if (!quoted && !angle && (c == ',' || c == ';' || c == '\n' || c == '\r')) {
        add(parts, cur);
        cur.setLength(0);
      } else {
        cur.append(c);
      }
    }
    add(parts, cur);
    return parts;
  }

  private static void add(List<String> parts, StringBuilder cur) {
    String s = cur.toString().strip();
    if (!s.isEmpty()) {
      parts.add(s);
    }
  }

  /** "Name <a@b.c>", "<a@b.c>" or "a@b.c". */
  private static Address fromText(String part, String what) throws NodeError {
    int lt = part.lastIndexOf('<');
    if (lt >= 0 && part.endsWith(">")) {
      String name = part.substring(0, lt).strip();
      if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
        name = name.substring(1, name.length() - 1).replace("\\\"", "\"");
      }
      return one(part.substring(lt + 1, part.length() - 1), name.isEmpty() ? null : name, what);
    }
    return one(part, null, what);
  }

  static Address one(String email, String name, String what) throws NodeError {
    String e = email == null ? "" : email.strip();
    if (!ADDRESS.matcher(e).matches()) {
      throw new NodeError(what + ": '" + Support.cut(e, 80) + "' is not an email address");
    }
    String n = name == null ? null : name.replaceAll("[\\r\\n]+", " ").strip();
    return new Address(e, n == null || n.isEmpty() ? null : n);
  }
}
