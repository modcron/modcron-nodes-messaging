// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.kit.Why;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Multipart;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.Sleeper;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Bot API of one bot, through the kit's {@link KitHttp}, so the house rules hold: a send (a
 * POST) is never sent again once it may have reached Telegram, a 429 is waited out for as long as
 * Telegram asks ({@code retry_after}), answers are read under the node's working memory, errors
 * are in Telegram's own words, and the bot token is blanked in every text. Every failure is the
 * kit's {@code CallFailed}, whose kind says what happened.
 *
 * <p>Telegram puts the token in the address's path ({@code /bot<token>/sendMessage}, {@code
 * /file/bot<token>/<file path>}), so the base address is the server alone and the token is given
 * to the client as a secret: the kit blanks it, also percent-encoded, wherever it writes the
 * address.
 */
final class BotApi implements AutoCloseable {
  /** The service's name in errors and log lines. */
  static final String SERVICE = "Telegram";

  /** How long Telegram holds a getUpdates open when nothing is new (its timeout), in seconds. */
  static final int LONG_POLL_SECONDS = 50;

  /** What a token from @BotFather looks like: the bot's number, a colon, then the key. */
  static final Pattern TOKEN = Pattern.compile("[0-9]{1,20}:[A-Za-z0-9_-]{20,100}");

  static final JsonMapper JSON = JsonMapper.builder().build();

  /** The most bytes of an answer that is not a file. */
  @SuppressWarnings("deprecation") // the kit's former default, which the released node had
  private static final long ANSWER_CAP = KitHttp.DEFAULT_ANSWER_CAP;

  private final KitHttp http;
  private final TelegramBot settings; // what it was made from: the token and the Bot API server
  private final String bot; // "/bot<token>"
  private final String files; // "/file/bot<token>"

  // How many messages or polls are using this client now, and whether it has been replaced (or its
  // node stopped): it is closed when both are so, never under a call still using it.
  private int inUse; // guarded by this
  private boolean retired; // guarded by this
  private boolean closed; // guarded by this

  BotApi(KitHttp http, TelegramBot settings, String token) {
    this.http = http;
    this.settings = settings;
    this.bot = "/bot" + token;
    this.files = "/file/bot" + token;
  }

  /**
   * The Bot API of the bot in the service a node names.
   *
   * @param waits the waits a stop ends: a trigger's own, or null for the host's (a processing
   *     node's)
   * @param attachmentCap the most bytes a downloaded file may have
   * @throws NodeError in words if there is no such service, no token, or not a token's shape
   */
  static BotApi of(NodeHost<?> host, String service, Sleeper waits, long attachmentCap)
      throws NodeError {
    return of(host, service, waits, attachmentCap, KitHttp.MAX_TRIES);
  }

  /** As above, with at most this many tries a call (1: each call is sent once, with no wait). */
  static BotApi of(NodeHost<?> host, String service, Sleeper waits, long attachmentCap, int tries)
      throws NodeError {
    return of(host, service, settings(host, service), waits, attachmentCap, tries);
  }

  /**
   * The service's settings as they are now: the server fills in its secret fields at each call, so
   * a bot token changed in the server's encrypted secrets file (which restarts no node) is seen here at once.
   *
   * @throws NodeError in words if there is no such service
   */
  static TelegramBot settings(NodeHost<?> host, String service) throws NodeError {
    if (service == null || service.isBlank()) {
      throw new MustChange("Choose a Telegram bot service");
    }
    TelegramBot b = host.service(service, TelegramBot.class);
    if (b == null) {
      throw new MustChange("There is no Telegram bot service named '" + service + "'");
    }
    return b;
  }

  /**
   * The bot's number: the part of its token before the colon, which is the bot's Telegram id (not
   * a secret: anyone the bot writes to sees it). A new token for the same bot keeps it.
   */
  String botNumber() {
    String t = settings.token() == null ? "" : settings.token().strip();
    int colon = t.indexOf(':');
    return colon > 0 ? t.substring(0, colon) : "";
  }

  /** Whether this client was made from these settings (the same token and Bot API server). */
  boolean uses(TelegramBot now) {
    return settings.equals(now);
  }

  /**
   * A node's client, kept from message to message (or poll to poll) and made again when the
   * service's settings change: a bot token changed on a running service is used from the next poll
   * or message on, with no reset. A replaced client is closed once the last call using it has
   * ended, so no call is cut off by a change seen by another call of the same node (a trigger by
   * hand beside a poll), nor by a stop while a handler is still sending; two calls that see the
   * change together make one new client, not two. After the stop no client is given out.
   */
  static final class Client {
    private final String service;
    private final Sleeper waits;
    private final long attachmentCap;
    private BotApi api; // guarded by this; null until there is one that works
    private boolean stopped; // guarded by this

    Client(String service, Sleeper waits, long attachmentCap) {
      this.service = service;
      this.waits = waits;
      this.attachmentCap = attachmentCap;
    }

    /**
     * The client for one message or poll, made from the service's settings as they are now; give
     * it back by closing the use.
     *
     * @throws NodeError in words if the service is gone or its token is not one (the client before
     *     is then kept), or the node has stopped
     */
    Use take(NodeHost<?> host) throws NodeError {
      return take(
          settings(host, service),
          b -> of(host, service, b, waits, attachmentCap, KitHttp.MAX_TRIES),
          host);
    }

    /** Makes a client from settings. */
    interface Maker {
      BotApi make(TelegramBot settings) throws NodeError;
    }

    Use take(TelegramBot now, Maker make, NodeHost<?> log) throws NodeError {
      synchronized (this) {
        if (stopped) {
          throw new NodeError(
              "The Telegram node has stopped: nothing more is sent through the bot service '"
                  + service
                  + "'");
        }
        BotApi before = api;
        if (before == null || !before.uses(now)) {
          api = make.make(now);
          if (before != null) {
            before.retire();
            if (log != null) {
              log.log()
                  .info(
                      "The Telegram bot service '"
                          + service
                          + "' changed: its new settings are used from now on");
            }
          }
        }
        api.enter();
        return new Use(api, api != before, before == null);
      }
    }

    /** The client as the node starts; it is used until the service's settings change. */
    synchronized void startWith(BotApi first) {
      if (stopped) {
        first.retire();
        return;
      }
      api = first;
    }

    /** As the node stops: the client is closed once no message or poll is using it. */
    void close() {
      BotApi a;
      synchronized (this) {
        stopped = true;
        a = api;
        api = null;
      }
      if (a != null) {
        a.retire();
      }
    }
  }

  /**
   * One message's or poll's use of a client: {@code changed} when it was made for this one (the
   * service's settings changed, or there was none), {@code first} when there was none before.
   */
  record Use(BotApi api, boolean changed, boolean first) implements AutoCloseable {
    @Override
    public void close() {
      api.leave();
    }
  }

  private synchronized void enter() {
    if (closed) {
      throw new IllegalStateException("closed");
    }
    inUse++;
  }

  private void leave() {
    boolean now;
    synchronized (this) {
      inUse--;
      now = retired && inUse == 0 && !closed;
      closed |= now;
    }
    if (now) {
      http.close();
    }
  }

  private void retire() {
    boolean now;
    synchronized (this) {
      retired = true;
      now = inUse == 0 && !closed;
      closed |= now;
    }
    if (now) {
      http.close();
    }
  }

  /** Whether it is closed (for tests). */
  synchronized boolean isClosed() {
    return closed;
  }

  private static BotApi of(
      NodeHost<?> host, String service, TelegramBot b, Sleeper waits, long attachmentCap, int tries)
      throws NodeError {
    String token = b.token() == null ? "" : b.token().strip();
    if (token.isEmpty()) {
      throw new NotSetUp(
          "Telegram is not set up yet: the bot service '"
              + service
              + "' needs its bot token (from @BotFather).");
    }
    if (!TOKEN.matcher(token).matches()) {
      // never the token itself, nor a part of it
      throw new MustChange(
          "The bot token of the Telegram bot service '"
              + service
              + "' is not one @BotFather gives (the bot's number, a colon, then 20 or more"
              + " letters, digits, - or _)");
    }
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, b.server());
    } catch (IllegalArgumentException e) {
      throw new MustChange(
          "The Bot API server of the Telegram bot service '" + service + "': " + Why.of(e));
    }
    kit.service(SERVICE)
        .secret(token)
        .attachmentCap(attachmentCap)
        // an answer that is not a file stops here; the kit has no stop of its own
        .answerCap(ANSWER_CAP)
        .maxTries(tries)
        .retryAfterFrom(BotApi::retryAfter)
        .errorWords(BotApi::words);
    if (waits != null) {
      kit.waits(waits);
    }
    return new BotApi(kit.build(), b, token);
  }

  /** Whether the node is simulated: the client makes one try and never waits. */
  boolean simulating() {
    return http.simulating();
  }

  /** The text with the token blanked. */
  String scrub(String text) {
    return http.scrub(text);
  }

  /**
   * A method that changes nothing (getMe, getUpdates, getFile, getChat), as a GET: safe to repeat,
   * so tried again after a lost connection or a 502, 503 or 504.
   *
   * @return Telegram's {@code result}
   */
  JsonNode read(String method, Map<String, String> query, Duration timeout) throws NodeError {
    KitRequest r = KitRequest.get(bot + "/" + method);
    query.forEach(r::query);
    if (timeout != null) {
      r.timeout(timeout);
    }
    return call(r, method);
  }

  /**
   * A method that changes something (sends, edits, deletes, answers), as a POST with a JSON body:
   * never sent again once it may have reached Telegram (only a 429, which says Telegram did
   * nothing, is waited out and tried again).
   *
   * @return Telegram's {@code result}
   */
  JsonNode write(String method, JsonNode body) throws NodeError {
    return call(KitRequest.post(bot + "/" + method).json(body), method);
  }

  /** As {@link #write}, with an upload form, streamed from its file as it is sent. */
  JsonNode write(String method, Multipart form) throws NodeError {
    return call(KitRequest.post(bot + "/" + method).body(form), method);
  }

  /**
   * Downloads a file by the path getFile gave, as an attachment-sized answer. Close it, or give its
   * body up to an attachment.
   */
  KitAnswer download(String filePath) throws NodeError {
    String path = filePath.startsWith("/") ? filePath : "/" + filePath;
    return http.send(KitRequest.get(files + path).asAttachment());
  }

  private JsonNode call(KitRequest r, String method) throws NodeError {
    JsonNode body;
    try (KitAnswer a = http.send(r)) {
      body = a.json();
    }
    if (!body.path("ok").asBoolean(false)) {
      String d = body.path("description").asString("");
      throw new NodeError(
          http.scrub(
              "Telegram did not carry out "
                  + method
                  + (d.isEmpty() ? " and gave no reason" : ": " + d)));
    }
    return body.path("result");
  }

  /**
   * Telegram's error answer in its own words, for the kit ({@code errorWords}): "Telegram answered
   * 403: Forbidden: bot was blocked by the user" from the answer's {@code description}; null (the
   * kit's own words) when it has none. A 409 also says what it means for a bot's updates.
   */
  static String words(int status, String answer) {
    String d = description(answer);
    if (d == null) {
      return null;
    }
    String w = "Telegram answered " + status + ": " + d;
    if (status == 409) {
      w +=
          ". Something else is reading this bot's updates: another Telegram In node (on this or"
              + " another server) or another program using the same bot token, or the bot has a"
              + " webhook set. Only one may read a bot's updates at a time";
    }
    return w;
  }

  /** The wait Telegram asks for in its error answer ({@code parameters.retry_after}), if any. */
  static Optional<Duration> retryAfter(String answer) {
    if (answer == null || !answer.strip().startsWith("{")) {
      return Optional.empty();
    }
    try {
      JsonNode s = JSON.readTree(answer).path("parameters").path("retry_after");
      return s.canConvertToLong() && s.asLong() >= 0
          ? Optional.of(Duration.ofSeconds(s.asLong()))
          : Optional.empty();
    } catch (RuntimeException notJson) {
      return Optional.empty();
    }
  }

  /** Telegram's {@code description} in an error answer, or null. */
  static String description(String answer) {
    if (answer == null || answer.isBlank() || !answer.strip().startsWith("{")) {
      return null;
    }
    try {
      JsonNode e = JSON.readTree(answer);
      String d = e.path("description").asString("").strip();
      return d.isEmpty() ? null : d;
    } catch (RuntimeException notJson) {
      return null;
    }
  }

  /** Closes it, once no message or poll is using it. */
  @Override
  public void close() {
    retire();
  }
}
