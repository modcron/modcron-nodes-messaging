// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Multipart;
import com.modcron.kit.Why;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.time.Duration;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * One way of sending to Discord (a webhook, a bot, or the answer to an interaction), through the
 * kit's {@link KitHttp}, so the house rules hold: a send (a POST or PATCH) is never sent again
 * once it may have reached Discord, a 429 is waited out for as long as Discord asks, answers are
 * read under the node's working memory, errors are in Discord's own words, and every token is
 * blanked in every text. Before a call it also waits for the rate-limit bucket Discord named in
 * an earlier answer ({@link Limits}). Made for one message, closed after it (the kit's JDK client
 * is shared; the node holds it open between messages).
 */
final class Api implements AutoCloseable {
  /** The service's name in errors and log lines. */
  static final String SERVICE = "Discord";

  /** What Discord asks every bot to send as its User-Agent. */
  static final String USER_AGENT =
      "DiscordBot (https://github.com/modcron/modcron-nodes-messaging, 0.1)";

  /** The largest answer read: Discord's answers to these calls are a few KiB. */
  static final long ANSWER_CAP = 1024 * 1024;

  static final JsonMapper JSON = JsonMapper.builder().build();

  /** How a message is sent. */
  enum Via {
    WEBHOOK("webhook"),
    BOT("bot"),
    INTERACTION("interaction");

    final String word;

    Via(String word) {
      this.word = word;
    }

    static Via of(String word) {
      for (Via v : values()) {
        if (v.word.equals(word)) {
          return v;
        }
      }
      return null;
    }
  }

  private final NodeHost<?> host;
  private final KitHttp http;
  private final Limits limits;
  private final Via via;
  /** What messages are made, edited and deleted under: a webhook's path, or a channel's. */
  private final String messages;
  /** The webhook, channel or application the limits are kept for. */
  private final String major;

  private Api(NodeHost<?> host, KitHttp http, Limits limits, Via via, String messages, String major) {
    this.host = host;
    this.http = http;
    this.limits = limits;
    this.via = via;
    this.messages = messages;
    this.major = major;
  }

  private static KitHttp.Builder base(NodeHost<?> host, String server, String service)
      throws NodeError {
    try {
      return KitHttp.of(host, server)
          .service(SERVICE)
          .answerCap(ANSWER_CAP)
          .retryAfterFrom(Api::retryAfter)
          .errorWords(Api::words)
          .header("User-Agent", USER_AGENT);
    } catch (IllegalArgumentException e) {
      throw new NodeError("The API server of '" + service + "': " + Why.of(e));
    }
  }

  /** Sends by a webhook. */
  static Api webhook(NodeHost<?> host, String service, Limits limits) throws NodeError {
    DiscordWebhook.Parsed w = webhookOf(host, service).parse(service);
    KitHttp http = base(host, w.server(), service).secret(w.token()).build();
    return new Api(host, http, limits, Via.WEBHOOK, w.path(), "webhook:" + w.id());
  }

  static DiscordWebhook webhookOf(NodeHost<?> host, String service) throws NodeError {
    if (Support.blank(service)) {
      throw new NodeError("Choose a Discord webhook service");
    }
    DiscordWebhook w = host.service(service, DiscordWebhook.class);
    if (w == null) {
      throw new NodeError("There is no Discord webhook service named '" + service + "'");
    }
    return w;
  }

  /** Sends as a bot, into the channel. */
  static Api bot(NodeHost<?> host, String service, String channel, Limits limits)
      throws NodeError {
    DiscordBot b = botOf(host, service);
    String token = b.key();
    KitHttp http =
        base(host, b.server(), service)
            .secret(token)
            .secretHeader("Authorization", "Bot " + token)
            .build();
    return new Api(host, http, limits, Via.BOT, "/channels/" + channel, "channel:" + channel);
  }

  static DiscordBot botOf(NodeHost<?> host, String service) throws NodeError {
    if (Support.blank(service)) {
      throw new NodeError("Choose a Discord bot service");
    }
    DiscordBot b = host.service(service, DiscordBot.class);
    if (b == null) {
      throw new NodeError("There is no Discord bot service named '" + service + "'");
    }
    return b;
  }

  /** Answers an interaction, by the application's id and the interaction's token. */
  static Api interaction(
      NodeHost<?> host, String service, String applicationId, String token, Limits limits)
      throws NodeError {
    if (Support.blank(service)) {
      throw new NodeError("Choose a Discord application service");
    }
    DiscordApp a = host.service(service, DiscordApp.class);
    if (a == null) {
      throw new NodeError("There is no Discord application service named '" + service + "'");
    }
    String app = Support.blank(a.applicationId()) ? applicationId : a.applicationId().strip();
    if (Support.blank(app) || !app.matches("[0-9]{1,25}")) {
      throw new NodeError(
          "There is no application ID: the interaction's applicationId is empty, and the service"
              + " '"
              + service
              + "' has none");
    }
    if (Support.blank(token) || !token.strip().matches("[A-Za-z0-9_.-]{8,500}")) {
      throw new NodeError(
          "There is no interaction token (Discord In's payload.token) to answer with, or it is not"
              + " one");
    }
    KitHttp http = base(host, a.server(), service).secret(token.strip()).build();
    return new Api(
        host, http, limits, Via.INTERACTION, "/webhooks/" + app + "/" + token.strip(), "app:" + app);
  }

  /** A hold on the kit's shared JDK client, for a node to keep from its start to its stop. */
  static KitHttp keep(NodeHost<?> host) {
    return KitHttp.of(host, DiscordBot.DISCORD).service(SERVICE).build();
  }

  Via via() {
    return via;
  }

  boolean simulating() {
    return http.simulating();
  }

  String scrub(String text) {
    return http.scrub(text);
  }

  // ---------------------------------------------------------------- calls

  /** The path messages are made at. */
  private String createPath() {
    return via == Via.BOT ? messages + "/messages" : messages;
  }

  private String messagePath(String id) {
    return messages + "/messages/" + id;
  }

  /** Makes a message; Discord's answer is the message ({@code wait=true} for a webhook). */
  JsonNode create(Object body, String threadId) throws NodeError {
    KitRequest r = KitRequest.post(createPath());
    if (via != Via.BOT) {
      r.query("wait", "true");
      if (!Support.blank(threadId)) {
        r.query("thread_id", threadId);
      }
    }
    return call(withBody(r, body), "POST create");
  }

  /** Edits a message this webhook, bot or interaction made. */
  JsonNode edit(String id, Object body, String threadId) throws NodeError {
    KitRequest r = KitRequest.patch(messagePath(id));
    if (via == Via.WEBHOOK && !Support.blank(threadId)) {
      r.query("thread_id", threadId);
    }
    return call(withBody(r, body), "PATCH edit");
  }

  JsonNode delete(String id, String threadId) throws NodeError {
    KitRequest r = KitRequest.delete(messagePath(id));
    if (via == Via.WEBHOOK && !Support.blank(threadId)) {
      r.query("thread_id", threadId);
    }
    return call(r, "DELETE delete");
  }

  /** A read that changes nothing, as a GET: the check of a token or a webhook as a node starts. */
  JsonNode read(String path) throws NodeError {
    return call(KitRequest.get(path), "GET read");
  }

  /** The check of a webhook: Discord's description of it (no sign-in is needed). */
  JsonNode self() throws NodeError {
    return read(via == Via.BOT ? "/users/@me" : messages);
  }

  private static KitRequest withBody(KitRequest r, Object body) {
    return body instanceof Multipart m ? r.body(m) : r.json((JsonNode) body);
  }

  private JsonNode call(KitRequest r, String route) throws NodeError {
    boolean waited = false;
    Duration wait = limits.waitFor(route, major, host.now());
    if (wait.isPositive() && !http.simulating()) {
      if (wait.compareTo(Limits.LONGEST) > 0) {
        throw new NodeError(
            "Discord has asked for calls here to wait "
                + words(wait)
                + ", which is longer than this node waits ("
                + words(Limits.LONGEST)
                + "); nothing was sent, so try again later");
      }
      host.log()
          .info(
              "Discord's rate limit for this "
                  + major.substring(0, major.indexOf(':'))
                  + " is used up: waiting "
                  + words(wait)
                  + " before the call");
      host.sleep(wait);
      waited = true;
    }
    try (KitAnswer a = http.send(r)) {
      limits.saw(route, major, a.headers(), host.now());
      return a.json();
    } catch (CallFailed f) {
      if (f.kind() == CallFailed.Kind.THROTTLED && f.retryAfter() != null) {
        limits.refused(route, major, f.retryAfter(), host.now());
      }
      throw f;
    } finally {
      if (waited) {
        host.log().debug("Discord's rate limit wait is over");
      }
    }
  }

  static String words(Duration d) {
    long s = (d.toMillis() + 999) / 1000;
    return s < 120 ? s + " s" : Math.round(s / 60.0) + " min";
  }

  // ---------------------------------------------------------------- Discord's words

  /**
   * Discord's error answer in its own words, for the kit: "Discord answered 404: Unknown Channel
   * (10003)", with what to check for the usual codes, and for a refused form the fields it
   * names. Null (the kit's own words) when the answer has no message.
   */
  static String words(int status, String answer) {
    JsonNode e = parse(answer);
    if (e == null) {
      return null;
    }
    String m = e.path("message").asString("").strip();
    if (m.isEmpty()) {
      return null;
    }
    int code = e.path("code").asInt(0);
    StringBuilder w = new StringBuilder("Discord answered ").append(status).append(": ").append(m);
    if (code != 0) {
      w.append(" (").append(code).append(")");
    }
    String form = formErrors(e.path("errors"));
    if (!form.isEmpty()) {
      w.append(": ").append(form);
    }
    String hint = hint(status, code);
    if (hint != null) {
      w.append(". ").append(hint);
    }
    return w.toString();
  }

  private static String hint(int status, int code) {
    return switch (code) {
      case 10003 -> "The channel does not exist, or the bot cannot see it";
      case 10008 -> "That message does not exist (any more), or is in another channel";
      case 10015 -> "The webhook was deleted, or its URL is wrong";
      case 10062 -> "The interaction is unknown: its token is wrong, or it ran out (a first answer"
          + " must come within 3 seconds, and answers are taken for 15 minutes)";
      case 50001 -> "The bot cannot see that channel: check it is in the server and may view the"
          + " channel";
      case 50013 -> "The bot lacks a permission here: check its rights in the channel";
      case 50027 -> "The token of the webhook or interaction is wrong or out of date";
      case 50006 -> "There is nothing to send: a text, an embed or a file is needed";
      case 40005 -> "The upload is too large for this server";
      case 50035 -> null;
      default -> status == 401 ? "The token was refused: for a bot, copy a new one from the"
          + " Developer Portal into the Discord bot service; for a webhook, copy its URL again" : null;
    };
  }

  /** Where a refused form went wrong: "embeds[0].title: Must be 256 or fewer in length". */
  static String formErrors(JsonNode errors) {
    java.util.List<String> found = new java.util.ArrayList<>();
    collect(errors, "", found);
    if (found.isEmpty()) {
      return "";
    }
    return String.join("; ", found.subList(0, Math.min(3, found.size())))
        + (found.size() > 3 ? "; and " + (found.size() - 3) + " more" : "");
  }

  private static void collect(JsonNode n, String at, java.util.List<String> out) {
    if (n == null || !n.isObject() || out.size() > 20) {
      return;
    }
    for (var en : n.properties()) {
      String name = en.getKey();
      JsonNode v = en.getValue();
      if (name.equals("_errors")) {
        for (JsonNode one : v) {
          out.add((at.isEmpty() ? "" : at + ": ") + one.path("message").asString(""));
        }
      } else {
        String child = at.isEmpty() ? name : name.matches("\\d+") ? at + "[" + name + "]" : at + "." + name;
        collect(v, child, out);
      }
    }
  }

  /** The wait Discord asks for in a 429's body ({@code retry_after}, seconds), if any. */
  static Optional<Duration> retryAfter(String answer) {
    JsonNode e = parse(answer);
    if (e == null) {
      return Optional.empty();
    }
    JsonNode s = e.path("retry_after");
    if (!s.isNumber()) {
      return Optional.empty();
    }
    return Optional.ofNullable(Limits.seconds(s.asString()));
  }

  private static JsonNode parse(String answer) {
    if (answer == null || !answer.strip().startsWith("{")) {
      return null;
    }
    try {
      return JSON.readTree(answer);
    } catch (RuntimeException notJson) {
      return null;
    }
  }

  @Override
  public void close() {
    http.close();
  }

  /** For tests: an object node. */
  static ObjectNode object() {
    return JSON.createObjectNode();
  }
}
