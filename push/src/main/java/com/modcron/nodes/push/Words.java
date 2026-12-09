// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each service's own error answers in plain words: Pushover ({@code {"status":0,"errors":[...]}}),
 * ntfy ({@code {"code":..,"http":..,"error":..}}) and Gotify ({@code {"error":..,"errorCode":..,
 * "errorDescription":..}}). Each returns the words for the kit to use as the error's text, or null
 * for the kit's own (a 429, a 5xx, or an answer it does not know).
 */
final class Words {
  private Words() {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static JsonNode tree(String answer) {
    try {
      return JSON.readTree(answer == null ? "" : answer);
    } catch (RuntimeException notJson) {
      return JSON.createObjectNode();
    }
  }

  private static String cut(String s) {
    return Support.cut(s.strip(), 200);
  }

  // ---------------------------------------------------------------- Pushover

  static List<String> pushoverErrors(String answer) {
    List<String> out = new ArrayList<>();
    JsonNode errors = tree(answer).path("errors");
    if (errors.isArray()) {
      for (JsonNode e : errors) {
        if (e.isString() && !e.asString().isBlank()) {
          out.add(cut(e.asString()));
        }
      }
    }
    return out;
  }

  /** Whether Pushover says its token or user key is wrong (it does so with a 400). */
  static boolean pushoverCredentials(String answer) {
    JsonNode t = tree(answer);
    return "invalid".equals(t.path("token").asString("")) || "invalid".equals(t.path("user").asString(""));
  }

  static String pushover(int status, String answer) {
    List<String> errors = pushoverErrors(answer);
    String said = errors.isEmpty() ? "" : ": " + String.join("; ", errors);
    JsonNode t = tree(answer);
    if ("invalid".equals(t.path("token").asString(""))) {
      return "Pushover refused the App token (" + status + said + "): check the token in the Pushover service: it is the"
          + " API token of an application at pushover.net, and the application must not be deleted";
    }
    if ("invalid".equals(t.path("user").asString(""))) {
      return "Pushover refused the User key (" + status + said + "): check the key in the Pushover service: it is the user or"
          + " group key from the Pushover home page, and the user needs an active device (and the Device name, if any,"
          + " must be one of theirs)";
    }
    return switch (status) {
      case 400 -> "Pushover refused the push (400 Bad Request)" + said;
      case 401, 403 -> "Pushover refused the sign-in (" + status + said + "): check the App token and the User key";
      case 413 -> "Pushover refused the push as too large (413 Payload Too Large)" + said;
      default -> null;
    };
  }

  // ---------------------------------------------------------------- ntfy

  private static String ntfySaid(String answer) {
    JsonNode t = tree(answer);
    String e = t.path("error").asString("").strip();
    return e.isEmpty() ? "" : ": " + cut(e);
  }

  static String ntfy(int status, String answer) {
    String said = ntfySaid(answer);
    return switch (status) {
      case 400 -> "ntfy refused the push (400 Bad Request" + said + ")";
      case 401 -> "ntfy refused the sign-in (401 Unauthorized" + said + "): the topic needs an access token or a user and"
          + " password, or the ones in the ntfy service are wrong";
      case 403 -> "ntfy denied access to the topic (403 Forbidden" + said + "): the token or user has no right to publish to"
          + " it, or the topic is reserved by someone else";
      case 404 -> "ntfy does not know this address (404 Not Found" + said + "): check the server in the ntfy service (and its"
          + " path, if it sits behind a proxy)";
      case 413 -> "ntfy refused the attachment as too large (413 Payload Too Large" + said + "): the server's limit is smaller"
          + " than the file; lower Largest attachment";
      case 507 -> "ntfy has no room for the attachment (507 Insufficient Storage" + said + "): the server's or the user's"
          + " attachment storage is full";
      default -> null;
    };
  }

  // ---------------------------------------------------------------- Gotify

  private static String gotifySaid(String answer) {
    JsonNode t = tree(answer);
    String d = t.path("errorDescription").asString("").strip();
    if (d.isEmpty()) {
      d = t.path("error").asString("").strip();
    }
    return d.isEmpty() ? "" : ": " + cut(d);
  }

  static String gotify(int status, String answer) {
    String said = gotifySaid(answer);
    return switch (status) {
      case 400 -> "Gotify refused the push (400 Bad Request" + said + ")";
      case 401 -> "Gotify refused the App token (401 Unauthorized" + said + "): check the token in the Gotify service: it must be"
          + " the token of an application (Apps), not of a client";
      case 403 -> "Gotify denied the push (403 Forbidden" + said + "): the token has no right to push";
      case 404 -> "Gotify does not know this address (404 Not Found" + said + "): check the server in the Gotify service (and its"
          + " path, if it sits behind a proxy)";
      default -> null;
    };
  }

  static String lower(String s) {
    return s.toLowerCase(Locale.ROOT);
  }
}
