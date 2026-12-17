// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Why;
import com.modcron.kit.Sleeper;
import com.modcron.node.Attachment;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * The Web API of one Slack bot, through the kit's {@link KitHttp}, so the house rules hold: a call
 * that changes something (a POST) is never sent again once it may have reached Slack, a 429 is
 * waited out for as long as Slack's {@code Retry-After} says, answers are read under the node's
 * working memory, and the bot token is blanked in every text.
 *
 * <p>Slack answers most refusals with status 200 and {@code {"ok":false,"error":"..."}}: those are
 * put in words here ({@link #words}). Every other failure is the kit's {@code CallFailed}, whose
 * kind says what happened.
 */
final class SlackApi implements AutoCloseable {
  /** The service's name in errors and log lines. */
  static final String SERVICE = "Slack";

  /** What a bot token looks like: xoxb-, then letters, digits and dashes. */
  static final Pattern TOKEN = Pattern.compile("xox[a-z]-[A-Za-z0-9-]{10,200}");

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final JsonNodeFactory F = JsonNodeFactory.instance;

  /** Slack's sign-in refusals: the token is wrong, revoked or the app is gone. */
  private static final java.util.Set<String> SIGN_IN =
      java.util.Set.of(
          "invalid_auth",
          "not_authed",
          "token_revoked",
          "token_expired",
          "account_inactive",
          "invalid_token",
          "no_permission",
          "org_login_required");

  /** The bot token was refused by Slack (not a lost connection): the alarm's reason. */
  static final class SignInRefused extends NodeError {
    SignInRefused(String message) {
      super(message);
    }
  }

  private final NodeHost<?> host;
  private final Sleeper waits;
  private final int tries;
  private final KitHttp http;
  private final SlackBot settings; // what it was made from
  private final String token;

  private SlackApi(
      NodeHost<?> host, Sleeper waits, int tries, KitHttp http, SlackBot settings, String token) {
    this.host = host;
    this.waits = waits;
    this.tries = tries;
    this.http = http;
    this.settings = settings;
    this.token = token;
  }

  /**
   * The Web API of the bot in the service a node names.
   *
   * @param waits the waits a stop ends: a trigger's own, or null for the host's (a processing
   *     node's)
   * @throws NodeError in words if there is no such service, no token, or not a token's shape
   */
  static SlackApi of(NodeHost<?> host, String service, Sleeper waits) throws NodeError {
    return of(host, service, waits, KitHttp.MAX_TRIES);
  }

  /** As above, with at most this many tries a call (1: each call is sent once, with no wait). */
  static SlackApi of(NodeHost<?> host, String service, Sleeper waits, int tries)
      throws NodeError {
    return of(host, service, settings(host, service), waits, tries);
  }

  /**
   * The service's settings as they are now: the server fills in its secret fields at each call, so
   * a token changed in the server's encrypted secrets file (which restarts no node) is seen here at once.
   *
   * @throws NodeError in words if there is no such service
   */
  static SlackBot settings(NodeHost<?> host, String service) throws NodeError {
    if (service == null || service.isBlank()) {
      throw new NodeError("Choose a Slack bot service");
    }
    SlackBot b = host.service(service, SlackBot.class);
    if (b == null) {
      throw new NodeError("There is no Slack bot service named '" + service + "'");
    }
    return b;
  }

  /**
   * This client if the service's settings are still the ones it was made from, else a new one made
   * from them (and this one closed): a token changed on a running service is used from the next
   * call on, with no reset.
   *
   * @throws NodeError in words if the service is gone or its new token is not one (this client is
   *     then kept, and closed with the node)
   */
  static SlackApi current(SlackApi now, NodeHost<?> host, String service, Sleeper waits)
      throws NodeError {
    SlackBot b = settings(host, service);
    if (now != null && now.settings.equals(b)) {
      return now;
    }
    SlackApi fresh = of(host, service, b, waits, KitHttp.MAX_TRIES);
    if (now != null) {
      now.close();
      host.log()
          .info(
              "The Slack bot service '"
                  + service
                  + "' changed: its new settings are used from now on");
    }
    return fresh;
  }

  /** Where the bot token is found: said in the log, as the status line is cut at 120 characters. */
  static String whereIsTheToken(String statusText) {
    return statusText.replaceAll("\\.$", "")
        + " (it is on the app's OAuth & Permissions page).";
  }

  private static SlackApi of(
      NodeHost<?> host, String service, SlackBot b, Sleeper waits, int tries) throws NodeError {
    String token = b.token() == null ? "" : b.token().strip();
    if (token.isEmpty()) {
      throw new NotSetUp(
          "Slack is not set up yet: the bot service '"
              + service
              + "' needs its Bot User OAuth Token.");
    }
    if (!TOKEN.matcher(token).matches()) {
      // never the token itself, nor a part of it
      throw new NodeError(
          "The bot token of the Slack bot service '"
              + service
              + "' is not one Slack gives (it starts with xoxb- and holds only letters, digits and"
              + " dashes): copy the Bot User OAuth Token from the app's OAuth & Permissions page");
    }
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, b.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError(
          "The Web API server of the Slack bot service '" + service + "': " + Why.of(e));
    }
    kit.service(SERVICE)
        .secretHeader("Authorization", "Bearer " + token)
        .secret(token)
        .maxTries(tries);
    if (b.signingSecret() != null && !b.signingSecret().isBlank()) {
      kit.secret(b.signingSecret().strip());
    }
    if (waits != null) {
      kit.waits(waits);
    }
    return new SlackApi(host, waits, tries, kit.build(), b, token);
  }

  /** Whether the node is simulated: the client makes one try and never waits. */
  boolean simulating() {
    return http.simulating();
  }

  /** The text with the bot token blanked. */
  String scrub(String text) {
    return http.scrub(text);
  }

  /**
   * A method that changes nothing (auth.test), as a GET: safe to repeat, so tried again after a
   * lost connection or a 502, 503 or 504.
   *
   * @return Slack's whole answer
   */
  JsonNode read(String method, Map<String, String> query) throws NodeError {
    KitRequest r = KitRequest.get("/" + method);
    query.forEach(r::query);
    return call(r, method);
  }

  /**
   * A method that changes something (a post), as a POST with a JSON body: never sent again once it
   * may have reached Slack (only a 429, which says Slack did nothing, is waited out and tried
   * again).
   *
   * @return Slack's whole answer
   */
  JsonNode write(String method, JsonNode body) throws NodeError {
    return call(KitRequest.post("/" + method).json(body), method);
  }

  /** As {@link #write}, with a form body ({@code files.getUploadURLExternal} takes one). */
  JsonNode writeForm(String method, Map<String, String> form) throws NodeError {
    StringBuilder b = new StringBuilder();
    form.forEach(
        (k, v) -> {
          if (b.length() > 0) {
            b.append('&');
          }
          b.append(URLEncoder.encode(k, StandardCharsets.UTF_8))
              .append('=')
              .append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
    return call(
        KitRequest.post("/" + method)
            .body(b.toString().getBytes(StandardCharsets.UTF_8), "application/x-www-form-urlencoded"),
        method);
  }

  /**
   * Sends a file's bytes to the address Slack gave for it, streamed from the attachment as it is
   * sent (never held whole), once: it is not sent again once it may have arrived.
   *
   * @throws NodeError in words if the address is not Slack's (or this server's), or the upload
   *     fails
   */
  void upload(String address, Attachment file) throws NodeError {
    URI u = uploadAddress(address);
    String origin = u.getScheme() + "://" + u.getRawAuthority();
    KitHttp.Builder kit = KitHttp.of(host, origin);
    kit.service(SERVICE).secret(token).maxTries(tries);
    if (waits != null) {
      kit.waits(waits);
    }
    try (KitHttp up = kit.build();
        KitAnswer a =
            up.send(
                KitRequest.post(u.toString()) // the whole address, as Slack gave it
                    .body(file::openStream, file.size(), "application/octet-stream"))) {
      if (a.status() / 100 != 2) {
        throw new NodeError("Slack took the file's bytes with status " + a.status());
      }
    } catch (IllegalArgumentException e) {
      throw new NodeError(scrub("The upload address Slack gave cannot be used: " + Why.of(e)));
    }
  }

  /**
   * Where Slack said to upload: Slack's own hosts (slack.com and its subdomains) or the Web API
   * server itself (a proxy or a stand-in), over https, with no user info; anything else is refused,
   * so a bad answer cannot send the file somewhere else.
   */
  URI uploadAddress(String address) throws NodeError {
    URI u;
    try {
      u = new URI(address == null ? "" : address.strip());
    } catch (java.net.URISyntaxException e) {
      throw new NodeError("Slack gave an upload address that is not an address");
    }
    String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
    String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
    URI api = URI.create(settings.server());
    boolean ownServer = h.equals(api.getHost().toLowerCase(Locale.ROOT)) && scheme.equals(api.getScheme());
    boolean slack = scheme.equals("https") && (h.equals("slack.com") || h.endsWith(".slack.com"));
    if (u.getRawUserInfo() != null || !(ownServer || slack)) {
      throw new NodeError(
          "Slack gave an upload address on another server (" + (h.isEmpty() ? "none" : h) + "): it was not used and nothing was uploaded");
    }
    return u;
  }

  private JsonNode call(KitRequest r, String method) throws NodeError {
    JsonNode body;
    try (KitAnswer a = http.send(r)) {
      body = a.json();
    }
    if (!body.path("ok").asBoolean(false)) {
      throw refused(method, body);
    }
    return body;
  }

  /** What Slack's {@code ok:false} answer says, in words. */
  NodeError refused(String method, JsonNode body) {
    String code = body.path("error").asString("");
    String text = scrub(words(method, code, body));
    return SIGN_IN.contains(code) ? new SignInRefused(text) : new NodeError(text);
  }

  /** Slack's error codes in plain words (the code stays in them). */
  static String words(String method, String code, JsonNode body) {
    String detail = "";
    JsonNode more = body.path("response_metadata").path("messages");
    if (more.isArray() && !more.isEmpty()) {
      StringBuilder b = new StringBuilder();
      int n = 0;
      for (JsonNode m : more) {
        if (n++ == 3) {
          b.append("; ...");
          break;
        }
        b.append(n == 1 ? "" : "; ").append(Support.cut(m.asString(""), 200));
      }
      detail = " (" + b + ")";
    }
    String said =
        switch (code) {
          case "" -> "Slack did not carry out " + method + " and gave no reason";
          case "channel_not_found" ->
              "Slack does not know that channel (channel_not_found), or the bot cannot see it: use"
                  + " the channel's ID (C0123..., or a person's U0123...), not its name, and for"
                  + " a private channel invite the bot first";
          case "not_in_channel" ->
              "The bot is not in that channel (not_in_channel): invite it with /invite, or give"
                  + " the app the chat:write.public scope to post in public channels it has not"
                  + " joined";
          case "is_archived" -> "That channel is archived (is_archived): nothing can be posted";
          case "msg_too_long" ->
              "Slack refused the text as too long (msg_too_long): it takes at most 40,000"
                  + " characters";
          case "no_text" ->
              "Slack found nothing to post (no_text): give text or blocks";
          case "invalid_blocks", "invalid_blocks_format" ->
              "Slack refused the blocks (" + code + "): they are not a valid Block Kit layout";
          case "missing_scope" -> {
            String needed = body.path("needed").asString("");
            yield "The app lacks a permission (missing_scope"
                + (needed.isEmpty() ? "" : ": it needs " + needed)
                + "): add it under OAuth & Permissions and reinstall the app";
          }
          case "invalid_auth", "not_authed", "token_revoked", "token_expired", "invalid_token" ->
              "Slack refused the bot token (" + code + "): copy the Bot User OAuth Token from the"
                  + " app's OAuth & Permissions page into the Slack bot service";
          case "account_inactive" ->
              "Slack refused the bot token (account_inactive): the app was removed from the"
                  + " workspace or its owner's account is deactivated";
          case "user_not_found" -> "Slack does not know that person (user_not_found)";
          case "restricted_action" ->
              "The workspace's settings do not let the bot post there (restricted_action)";
          case "ratelimited", "rate_limited" ->
              "Slack says the app is posting too fast (" + code + ")";
          case "too_many_attachments" -> "Slack takes at most 100 attachments in one post";
          case "file_uploads_disabled" ->
              "The workspace has file uploads turned off (file_uploads_disabled)";
          case "invalid_arguments", "invalid_arg_name", "invalid_array_arg", "invalid_charset" ->
              "Slack refused the request as malformed (" + code + ")";
          case "fatal_error", "internal_error", "service_unavailable", "request_timeout" ->
              "Slack failed on its side (" + code + "); it may or may not have carried out"
                  + " " + method;
          default -> "Slack did not carry out " + method + ": " + code;
        };
    return said + detail;
  }

  /** What checking the bot token found. */
  record Checked(boolean alarmed, String userId, String botId) {}

  /**
   * Checks the bot token with auth.test, once, as a node starts (also when simulated: it changes
   * nothing), and writes the bot's name and workspace to the node log. A refused token raises the
   * node's alarm; a Slack that cannot be reached now is only logged: each call says so itself.
   */
  static Checked check(NodeHost<?> host, String service) {
    return check(host, service, true);
  }

  /**
   * As above; {@code say} false leaves the node's status alone when the service has no bot token
   * yet (a node that has already said what else it waits for).
   */
  static Checked check(NodeHost<?> host, String service, boolean say) {
    try (SlackApi once = SlackApi.of(host, service, null, 1)) {
      JsonNode me = once.read("auth.test", Map.of());
      host.log()
          .info(
              "Acting as the Slack bot "
                  + me.path("user").asString("")
                  + " in the workspace "
                  + me.path("team").asString(""));
      return new Checked(false, me.path("user_id").asString(""), me.path("bot_id").asString(""));
    } catch (NotSetUp waiting) {
      if (say) {
        host.statusText(waiting.getMessage()); // waiting for a person: no alarm, no error line
        host.log().info(whereIsTheToken(waiting.getMessage()));
      }
      return new Checked(false, "", "");
    } catch (SignInRefused e) {
      host.alarm(e.getMessage());
      host.log().error(e.getMessage());
      return new Checked(true, "", "");
    } catch (com.modcron.kit.CallFailed f) {
      if (f.kind() == com.modcron.kit.CallFailed.Kind.SIGN_IN_REFUSED) {
        host.alarm(f.getMessage());
        host.log().error(f.getMessage());
        return new Checked(true, "", "");
      }
      host.log().warn("Could not check the bot token with Slack now: " + f.getMessage());
    } catch (NodeError e) {
      host.log().warn("Could not check the bot token with Slack: " + e.getMessage());
    }
    return new Checked(false, "", "");
  }

  @Override
  public void close() {
    http.close();
  }
}
