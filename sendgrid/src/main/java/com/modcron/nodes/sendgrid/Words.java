// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SendGrid's error answers in plain words. SendGrid answers a refusal with {@code {"errors":
 * [{"message": ..., "field": ..., "help": ...}]}}; each entry is named by the field of the email it
 * is about, as the node's own field label.
 */
final class Words {
  private Words() {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The most errors of one answer put into words. */
  static final int MOST_LISTED = 10;

  /** One error of an answer. */
  record Problem(String field, String message) {}

  static List<Problem> problems(String answer) {
    List<Problem> out = new ArrayList<>();
    try {
      JsonNode errors = JSON.readTree(answer == null ? "" : answer).path("errors");
      if (errors.isArray()) {
        for (JsonNode e : errors) {
          String message = e.path("message").asString("").strip();
          String field = e.path("field").isString() ? e.path("field").asString().strip() : "";
          if (!message.isEmpty() || !field.isEmpty()) {
            out.add(new Problem(field, message));
          }
        }
      }
    } catch (RuntimeException notJson) {
      // no list: the kit quotes the start of the answer
    }
    return out;
  }

  /**
   * What SendGrid said, in words, for the kit to use as the error's text; null for the kit's own
   * (429 and 5xx, and any answer this does not know).
   */
  static String of(int status, String answer) {
    List<Problem> ps = problems(answer);
    switch (status) {
      case 400 -> {
        if (ps.isEmpty()) {
          return "SendGrid refused the email as malformed (400 Bad Request)";
        }
        return "SendGrid refused the email (400 Bad Request), field by field: " + list(ps);
      }
      case 401 -> {
        return "SendGrid refused the API key (401 Unauthorized"
            + said(ps)
            + "): check the key in the SendGrid account service: it must be a current key with the"
            + " Mail Send permission, and the region must be the one of its account (a key of an EU"
            + " account is refused by the global server)";
      }
      case 403 -> {
        if (senderNotVerified(answer)) {
          return "SendGrid refused the sender (403 Forbidden): the From address is not a verified sender"
              + " of the account. Verify it in SendGrid under Sender Authentication (a single sender"
              + " or its domain), or send from an address that is verified"
              + said(ps);
        }
        return "SendGrid refused the account's right to send (403 Forbidden"
            + said(ps)
            + "): the API key may lack the Mail Send permission, the account may be suspended, or"
            + " SendGrid may not allow calls from this server's address (IP access management)";
      }
      case 413 -> {
        return "SendGrid refused the email as too large (413 Payload Too Large): it takes at most 30 MB"
            + " in all, attachments included";
      }
      default -> {
        return null;
      }
    }
  }

  /** Whether the answer says the sender, not the key, was refused. */
  static boolean senderNotVerified(String answer) {
    for (Problem p : problems(answer)) {
      String m = p.message().toLowerCase(Locale.ROOT);
      if (p.field().equals("from") || p.field().startsWith("from.") || m.contains("verified sender")
          || m.contains("sender identity")) {
        return true;
      }
    }
    return false;
  }

  private static String said(List<Problem> ps) {
    if (ps.isEmpty()) {
      return "";
    }
    return ": " + Support.cut(ps.getFirst().message(), 200);
  }

  private static String list(List<Problem> ps) {
    StringBuilder b = new StringBuilder();
    int n = 0;
    for (Problem p : ps) {
      if (n++ == MOST_LISTED) {
        b.append("; and ").append(ps.size() - MOST_LISTED).append(" more");
        break;
      }
      if (n > 1) {
        b.append("; ");
      }
      String label = label(p.field());
      if (label.isEmpty()) {
        b.append(Support.cut(p.message(), 200));
      } else {
        b.append(label).append(": ").append(Support.cut(p.message(), 200));
      }
    }
    return b.toString();
  }

  /** The node's own name for the field SendGrid names, with SendGrid's name in brackets. */
  static String label(String field) {
    if (field == null || field.isBlank()) {
      return "";
    }
    String f = field;
    String own;
    if (f.startsWith("personalizations")) {
      String rest = f.replaceFirst("^personalizations(\\.\\d+)?\\.?", "");
      own =
          rest.startsWith("to") ? "To"
              : rest.startsWith("cc") ? "Cc"
              : rest.startsWith("bcc") ? "Bcc"
              : rest.startsWith("dynamic_template_data") ? "Template data"
              : rest.startsWith("send_at") ? "Send at"
              : rest.startsWith("headers") ? "Header fields"
              : rest.startsWith("subject") ? "Subject"
              : null;
    } else if (f.equals("from") || f.startsWith("from.")) {
      own = "From";
    } else if (f.startsWith("reply_to")) {
      own = "Reply-To";
    } else if (f.equals("subject")) {
      own = "Subject";
    } else if (f.startsWith("content")) {
      own = "Text or HTML";
    } else if (f.startsWith("attachments")) {
      own = "Attachments";
    } else if (f.startsWith("template_id")) {
      own = "Template";
    } else if (f.startsWith("send_at")) {
      own = "Send at";
    } else if (f.startsWith("categories")) {
      own = "Categories";
    } else if (f.startsWith("headers")) {
      own = "Header fields";
    } else {
      own = null;
    }
    return own == null ? f : own + " (" + f + ")";
  }
}
