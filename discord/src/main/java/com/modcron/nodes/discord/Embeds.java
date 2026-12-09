// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.Problem;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Embeds: the cards of a Discord message, made from the rows and the JSON, within Discord's limits. */
final class Embeds {
  private Embeds() {}

  static final int TITLE = 256;
  static final int DESCRIPTION = 4096;
  static final int FIELDS = 25;
  static final int FIELD_NAME = 256;
  static final int FIELD_VALUE = 1024;
  static final int FOOTER = 2048;
  static final int AUTHOR = 256;

  /**
   * The embeds of one send: the rows, then the JSON, checked against Discord's limits in words
   * before anything is sent.
   */
  static ArrayNode build(List<Discord.Embed> rows, String json, Message in) throws NodeError {
    ArrayNode all = Support.F.arrayNode();
    int n = 0;
    if (rows != null) {
      for (Discord.Embed e : rows) {
        n++;
        if (e == null) {
          continue;
        }
        ObjectNode o = row(e, in, n);
        if (!o.isEmpty()) {
          all.add(o);
        }
      }
    }
    String text = Support.render(json, in).strip();
    if (!text.isEmpty()) {
      if (text.length() > Discord.MAX_EMBEDS_JSON) {
        throw new NodeError(
            "The embeds JSON is " + text.length() + " characters; at most " + Discord.MAX_EMBEDS_JSON + " are read");
      }
      JsonNode parsed;
      try {
        parsed = Api.JSON.readTree(text);
      } catch (RuntimeException e) {
        throw new NodeError("The embeds JSON is not JSON: " + Support.cut(com.modcron.kit.Why.of(e), 120));
      }
      if (parsed.isObject()) {
        all.add(parsed);
      } else if (parsed.isArray()) {
        for (JsonNode one : parsed) {
          all.add(one);
        }
      } else {
        throw new NodeError("The embeds JSON must be a list of embeds (or one embed), each in { }");
      }
    }
    if (all.size() > Discord.MAX_EMBEDS) {
      throw new NodeError(
          "There are " + all.size() + " embeds; Discord takes at most " + Discord.MAX_EMBEDS + " in one Discord message");
    }
    long total = 0;
    int i = 0;
    for (JsonNode e : all) {
      if (!e.isObject()) {
        throw new NodeError("Embed " + (i + 1) + " of the embeds JSON is not an object { }");
      }
      total += limits(e, i + 1);
      i++;
    }
    if (total > Discord.MAX_EMBED_TOTAL) {
      throw new NodeError(
          "The embeds have " + total + " characters in all; Discord takes at most " + Discord.MAX_EMBED_TOTAL + " over every embed of one Discord message");
    }
    return all;
  }

  private static ObjectNode row(Discord.Embed e, Message in, int n) throws NodeError {
    ObjectNode o = Support.F.objectNode();
    put(o, "title", Support.render(e.title(), in).strip());
    put(o, "description", Support.render(e.description(), in));
    put(o, "url", Support.text(e.url(), in));
    String color = Support.text(e.color(), in);
    if (!color.isEmpty()) {
      o.put("color", color(color, n));
    }
    String author = Support.text(e.author(), in);
    if (!author.isEmpty()) {
      o.putObject("author").put("name", author);
    }
    String footer = Support.text(e.footer(), in);
    if (!footer.isEmpty()) {
      o.putObject("footer").put("text", footer);
    }
    String image = Support.text(e.imageUrl(), in);
    if (!image.isEmpty()) {
      o.putObject("image").put("url", image);
    }
    String thumb = Support.text(e.thumbnailUrl(), in);
    if (!thumb.isEmpty()) {
      o.putObject("thumbnail").put("url", thumb);
    }
    String fields = Support.render(e.fields(), in);
    if (!fields.isBlank()) {
      ArrayNode list = o.putArray("fields");
      for (String line : fields.split("\\R")) {
        if (line.isBlank()) {
          continue;
        }
        String[] p = line.split("\\|", -1);
        if (p.length < 2 || p.length > 3 || p[0].isBlank() || p[1].isBlank()) {
          throw new NodeError(
              "Embed " + n + ": a field line must be name | value (or name | value | inline), not '" + Support.cut(line, 60) + "'");
        }
        ObjectNode f = list.addObject();
        f.put("name", p[0].strip());
        f.put("value", p[1].strip());
        if (p.length == 3) {
          String flag = p[2].strip();
          if (!flag.equalsIgnoreCase("inline")) {
            throw new NodeError("Embed " + n + ": the third part of a field line must be 'inline' or nothing, not '" + Support.cut(flag, 20) + "'");
          }
          f.put("inline", true);
        }
      }
    }
    return o;
  }

  private static void put(ObjectNode o, String name, String value) {
    if (!value.isBlank()) {
      o.put(name, value);
    }
  }

  /** A colour as Discord wants it: a whole number. */
  static int color(String text, int n) throws NodeError {
    String t = text.strip();
    try {
      if (t.startsWith("#")) {
        t = t.substring(1);
        if (t.length() == 6) {
          return Integer.parseInt(t, 16);
        }
      } else if (t.matches("[0-9]{1,8}")) {
        long v = Long.parseLong(t);
        if (v <= 0xFFFFFF) {
          return (int) v;
        }
      }
    } catch (NumberFormatException ignored) {
      // said below
    }
    throw new NodeError("Embed " + n + ": the colour must be like #5865F2 or a number up to 16777215, not '" + Support.cut(text, 20) + "'");
  }

  /** Checks one embed's limits; returns the characters Discord counts in it. */
  private static long limits(JsonNode e, int n) throws NodeError {
    long total = 0;
    total += within(e.path("title"), TITLE, "title", n);
    total += within(e.path("description"), DESCRIPTION, "description", n);
    total += within(e.path("footer").path("text"), FOOTER, "footer", n);
    total += within(e.path("author").path("name"), AUTHOR, "author", n);
    JsonNode fields = e.path("fields");
    if (fields.isArray()) {
      if (fields.size() > FIELDS) {
        throw new NodeError("Embed " + n + " has " + fields.size() + " fields; Discord takes at most " + FIELDS);
      }
      for (JsonNode f : fields) {
        total += within(f.path("name"), FIELD_NAME, "field name", n);
        total += within(f.path("value"), FIELD_VALUE, "field value", n);
      }
    }
    return total;
  }

  private static int within(JsonNode text, int max, String what, int n) throws NodeError {
    if (!text.isString()) {
      return 0;
    }
    int len = text.asString().length();
    if (len > max) {
      throw new NodeError("Embed " + n + ": the " + what + " is " + len + " characters; Discord takes at most " + max);
    }
    return len;
  }

  /** The draft check of the rows: what can be seen without a Modcron message. */
  static List<Problem> check(List<Discord.Embed> rows) {
    List<Problem> problems = new ArrayList<>();
    if (rows == null) {
      return problems;
    }
    int n = 0;
    for (Discord.Embed e : rows) {
      n++;
      if (e == null) {
        continue;
      }
      if (!Support.blank(e.color()) && !e.color().contains("{{")) {
        try {
          color(e.color(), n);
        } catch (NodeError bad) {
          problems.add(Problem.error("embeds", bad.getMessage()));
        }
      }
      if (!Support.blank(e.title()) && !e.title().contains("{{") && e.title().length() > TITLE) {
        problems.add(Problem.error("embeds", "Embed " + n + ": a title takes at most " + TITLE + " characters."));
      }
      if (!Support.blank(e.description())
          && !e.description().contains("{{")
          && e.description().length() > DESCRIPTION) {
        problems.add(Problem.error("embeds", "Embed " + n + ": a description takes at most " + DESCRIPTION + " characters."));
      }
      for (String[] t : new String[][] {{"title", e.title()}, {"description", e.description()}, {"link", e.url()}, {"colour", e.color()}, {"author", e.author()}, {"footer", e.footer()}, {"picture", e.imageUrl()}, {"small picture", e.thumbnailUrl()}, {"fields", e.fields()}}) {
        Support.checkTemplate("embeds", t[1], problems);
      }
    }
    return problems;
  }
}
