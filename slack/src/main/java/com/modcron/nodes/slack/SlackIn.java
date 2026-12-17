// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import com.modcron.kit.FlowBusy;
import com.modcron.kit.NotSetUp;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.HttpReply;
import com.modcron.node.HttpRequest;
import com.modcron.node.MemoryEstimate;
import com.modcron.node.MemoryLease;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeType;
import com.modcron.node.Overloaded;
import com.modcron.node.PendingReply;
import com.modcron.node.Problem;
import com.modcron.node.Registration;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Slack In: what people say to a Slack app, as Slack's Events API sends it to an address on the
 * server's HTTP listener for flows. A request is read only if Slack signed it (the app's signing
 * secret, no older than five minutes); the {@code url_verification} challenge is answered; a
 * {@code message} or {@code app_mention} event goes into the flow as one Modcron message, and Slack
 * is told 200 at once, without waiting for the flow (it gives a request three seconds). A request
 * Slack sends again (it had no answer in time) is recognised by its event id and not sent twice.
 */
@NodeType(
    id = "slack-in",
    name = "Slack In",
    category = "messaging",
    icon = "brand-slack",
    takesOutsideInput = true,
    description =
        "Receives what people say to a Slack app, through Slack's Events API: one Modcron message"
            + " per Slack message in a channel the bot is in (the event 'message') or per mention of the"
            + " bot ('app_mention'), with the channel, the sender, the text and file references in the"
            + " same shape for each. Slack sends the events to an address on the server's HTTP"
            + " listener for flows, so the server must be reachable from the internet at that"
            + " address: give it to Slack as the app's Request URL (under Event Subscriptions),"
            + " which Slack checks at once. Only requests Slack signed with the app's signing"
            + " secret are taken, and none older than five minutes; anything else is refused with"
            + " 401 and counted in the node log. Slack is answered 200 at once, before the flow"
            + " has the Modcron message, as it asks for an answer within three seconds; a flow"
            + " that is backed up answers 503 and Slack sends the event again. An event Slack sends"
            + " again is not sent twice (the server remembers the last 5,000; a restart forgets"
            + " them). A mention in a channel the bot is in arrives from Slack as both a 'message' and an"
            + " 'app_mention' event: it is sent once, with mentioned true. The bot's own"
            + " Slack messages are never sent, other bots' only if asked for. Anyone in a channel can"
            + " talk to the bot: name the channels it may hear in Allowed channels before a flow"
            + " acts on commands. Slack's Socket Mode is not supported."
            + Help.NOT_TRIED)
public class SlackIn implements TriggerNode<SlackIn.Config> {

  /** The most a request's body may be; Slack's events are far smaller. */
  static final int MAX_BODY = 2 * 1024 * 1024;

  /** How old (or how far ahead) a request's timestamp may be, in seconds, as Slack advises. */
  static final long TOLERANCE_SECONDS = 300;

  /** The event ids remembered to recognise a repeat. */
  static final int REMEMBERED = 5_000;

  static final List<String> KINDS = List.of("message", "app_mention");

  /** A channel's, group's or person's id. */
  static final Pattern ID = Pattern.compile("[A-Z][A-Z0-9]{2,30}");

  /** Message kinds that are a person (or bot) saying something new; every other subtype is a change. */
  static final Set<String> SAYINGS = Set.of("thread_broadcast", "file_share", "bot_message", "me_message");

  public record Config(
      @Field(
              label = "Bot",
              kind = FieldKind.SERVICE,
              serviceType = "slack-bot",
              required = true,
              help = Help.BOT + " Its signing secret is what Slack In checks requests with.")
          String bot,
      @Field(
              label = "Path",
              required = true,
              defaultValue = "\"/slack/events\"",
              help =
                  "The path of the address Slack sends events to, for example /slack/events. On the"
                      + " default listener it follows /hooks/<namespace id>, so the Request URL for"
                      + " Slack is https://<your server>/hooks/<namespace id>/slack/events; on"
                      + " another listener it is the whole path. Unique per listener: give each"
                      + " Slack app its own.")
          String path,
      @Field(
              label = "Listener",
              kind = FieldKind.LISTENER,
              pathField = "path",
              help =
                  "Which HTTP listener for flows receives Slack's requests. Empty is the standard"
                      + " one. It must be reachable from the internet (Slack calls it, over"
                      + " https).")
          String listener,
      @Field(
              label = "Events",
              kind = FieldKind.MULTISELECT,
              options = {"message", "app_mention"},
              defaultValue = "[\"message\",\"app_mention\"]",
              required = true,
              help =
                  "What to receive. 'message': something said in a channel, group or conversation"
                      + " the bot is in (also subscribe the app to the events message.channels,"
                      + " message.groups, message.im or message.mpim, as wanted). 'app_mention': the"
                      + " bot was mentioned (subscribe the app to app_mention). A mention in a"
                      + " channel the bot is in arrives from Slack as both kinds; with both picked it"
                      + " is sent once, with mentioned true (kind is the one that came first)."
                      + " Events of a"
                      + " kind not picked are answered 200 and dropped.")
          List<String> events,
      @Field(
              label = "Allowed channels",
              kind = FieldKind.LIST,
              help =
                  "Optional. The IDs of the channels to hear (C0123ABCD, G... for private ones, D..."
                      + " for a conversation with the bot). Events from any other channel are"
                      + " dropped and counted in the node log. Empty hears every channel the bot is"
                      + " in. Anyone in a channel can talk to the bot, so name them here for any"
                      + " flow that acts on what it hears.")
          List<String> allowedChannels,
      @Field(
              label = "Include other bots",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              help =
                  "Off: what other bots and apps post is dropped (counted in the node log), so two"
                      + " bots cannot answer each other for ever. On: it is sent too, with"
                      + " botId set. The bot's own Slack messages are never sent either way.")
          Boolean includeBots) {}

  private final FlowBusy busy = new FlowBusy();
  private final Seen seen = new Seen(REMEMBERED);
  /** The Slack messages (channel and ts) already sent, so a mention heard as both kinds is sent once. */
  private final Seen said = new Seen(REMEMBERED);
  private final Counted dropped = new Counted("Dropped events");
  private final Counted refused = new Counted("Refused requests");
  private final Counted unusable = new Counted("Requests that could not be taken");
  private volatile Registration registration;
  private volatile boolean waitingForSecret;
  private volatile boolean statusMaybeSet = true; // cleared once a request is taken
  private volatile String ownUser = "";
  private volatile String ownBot = "";

  /** The Request URL's path, with its leading slash. */
  static String normalise(String path) {
    String p = path == null ? "" : path.strip();
    return p.startsWith("/") ? p : "/" + p;
  }

  static String listenerOf(String listener) {
    return listener == null || listener.isBlank() ? "default" : listener.strip();
  }

  @Override
  public void start(TriggerHost<Config> host) throws Exception {
    Config c = host.config();
    listen(host);
    try {
      SlackBot b = SlackApi.settings(host, c.bot());
      if (b.signingSecret() == null || b.signingSecret().isBlank()) {
        waitingForSecret = true;
        host.statusText(
            "Slack is not set up yet: the bot service '"
                + c.bot()
                + "' needs the app's Signing Secret (Basic Information page).");
        host.log()
            .info(
                "Slack In is not set up yet: the bot service '"
                    + c.bot()
                    + "' needs the app's Signing Secret (Basic Information page); until then it"
                    + " refuses requests.");
      }
    } catch (NodeError e) {
      host.alarm(e.getMessage());
      host.log().error(e.getMessage());
      return;
    }
    SlackApi.Checked ok = SlackApi.check(host, c.bot(), !waitingForSecret);
    ownUser = ok.userId();
    ownBot = ok.botId();
  }

  /** Starts listening for Slack's requests at the node's path. */
  void listen(TriggerHost<Config> host) {
    Config c = host.config();
    registration =
        host.http(listenerOf(c.listener()))
            .listen("POST", normalise(c.path()), (request, reply) -> handle(host, request, reply));
  }

  @Override
  public void stop(TriggerHost<Config> host) {
    Registration r = registration;
    registration = null;
    if (r != null) {
      r.close();
    }
    dropped.flush(host);
    refused.flush(host);
    unusable.flush(host);
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.path()) || c.path().strip().equals("/")) {
      problems.add(Problem.error("path", "Give the path Slack sends events to, such as /slack/events."));
    } else if (c.path().contains("{{")) {
      problems.add(Problem.error("path", "The path is fixed: it cannot use {{path}}."));
    }
    if (c.events() == null || c.events().isEmpty()) {
      problems.add(Problem.error("events", "Choose at least one of " + String.join(", ", KINDS) + "."));
    } else {
      for (String e : c.events()) {
        if (!KINDS.contains(e)) {
          problems.add(Problem.error("events", "'" + e + "' is not one of " + String.join(", ", KINDS) + "."));
        }
      }
    }
    if (c.allowedChannels() != null) {
      for (String ch : c.allowedChannels()) {
        if (ch != null && !ch.isBlank() && !ID.matcher(ch.strip()).matches()) {
          problems.add(
              Problem.error(
                  "allowedChannels",
                  "'"
                      + Support.cut(ch.strip(), 40)
                      + "' is not a Slack ID (such as C0123ABCD): names are not used, as they change."));
        }
      }
    }
    return problems;
  }

  // ---------------------------------------------------------------- one request

  private void handle(TriggerHost<Config> host, HttpRequest request, PendingReply reply) {
    HttpReply answer;
    try {
      answer = answer(host, request);
    } catch (Overloaded e) {
      answer = busy.answer(host.log(), e); // the flow, or the server's memory, is backed up
    } catch (TriggerDisabled e) {
      answer = HttpReply.text(503, "Unavailable.");
    } catch (RuntimeException e) {
      host.log().error("A Slack request could not be taken: " + Support.cut(String.valueOf(e), 200));
      answer = HttpReply.text(500, "Could not be taken.");
    }
    reply.send(answer);
  }

  private HttpReply answer(TriggerHost<Config> host, HttpRequest request) {
    Config c = host.config();
    String secret;
    try {
      SlackBot b = SlackApi.settings(host, c.bot());
      secret = b.signingSecret() == null ? "" : b.signingSecret().strip();
    } catch (NodeError e) {
      unusable.add(host, e.getMessage());
      return HttpReply.text(503, "Unavailable.");
    }
    if (secret.isEmpty()) {
      unusable.add(host, "a request while the Slack bot service '" + c.bot() + "' has no signing secret yet");
      return HttpReply.text(503, "Unavailable.");
    }
    if (statusMaybeSet) {
      statusMaybeSet = false;
      host.statusText(null); // the signing secret is there now, and requests are taken
    }
    byte[] body = request.body();
    if (body.length > MAX_BODY) {
      refused.add(host, "a body of " + Support.mib(body.length) + ", over the " + Support.mib(MAX_BODY) + " taken");
      return HttpReply.text(413, "Too large.");
    }
    String why = signatureProblem(secret, request.header("x-slack-request-timestamp"),
        request.header("x-slack-signature"), body, host.now().getEpochSecond());
    if (why != null) {
      refused.add(host, why);
      return HttpReply.text(401, "Not signed by Slack.");
    }
    String type = request.contentType() == null ? "" : request.contentType().toLowerCase();
    if (type.contains("x-www-form-urlencoded")) {
      // Slack's ssl_check (and, were it sent here, a slash command or button press, which this node
      // does not take)
      String text = new String(body, StandardCharsets.UTF_8);
      if (text.startsWith("ssl_check=1") || text.contains("&ssl_check=1")) {
        return HttpReply.status(200);
      }
      unusable.add(host, "a request that is not an Events API one (a slash command or interactive"
          + " payload, perhaps: this node takes only Events API requests)");
      return HttpReply.text(400, "Not an Events API request.");
    }
    try (MemoryLease lease = host.memory().reserve(MemoryEstimate.jsonText(body.length))) {
      JsonNode json;
      try {
        json = SlackApi.JSON.readTree(body);
      } catch (RuntimeException e) {
        unusable.add(host, "a signed request whose body is not JSON");
        return HttpReply.text(400, "Not JSON.");
      }
      return event(host, c, json);
    }
  }

  /** Why a request's signature is no good, or null when it is Slack's. */
  static String signatureProblem(
      String secret, String timestamp, String signature, byte[] body, long nowSeconds) {
    if (signature == null || signature.isBlank() || timestamp == null || timestamp.isBlank()) {
      return "a request with no Slack signature or timestamp";
    }
    long ts;
    try {
      ts = Long.parseLong(timestamp.strip());
    } catch (NumberFormatException e) {
      return "a request whose timestamp is not a number";
    }
    if (Math.abs(nowSeconds - ts) > TOLERANCE_SECONDS) {
      return "a request whose timestamp is "
          + Math.abs(nowSeconds - ts)
          + " s "
          + (nowSeconds > ts ? "old" : "ahead")
          + " (at most " + TOLERANCE_SECONDS + " s is taken; is the server's clock right?)";
    }
    String expected = "v0=" + hex(hmac(secret, ("v0:" + ts + ":").getBytes(StandardCharsets.UTF_8), body));
    boolean same =
        MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8),
            signature.strip().toLowerCase().getBytes(StandardCharsets.UTF_8));
    return same ? null : "a request whose signature is not the app's (a wrong signing secret, or not Slack)";
  }

  /** The signature Slack puts on a request: {@code v0=} and the hex HMAC-SHA256 of {@code v0:ts:body}. */
  static String sign(String secret, long timestamp, byte[] body) {
    return "v0=" + hex(hmac(secret, ("v0:" + timestamp + ":").getBytes(StandardCharsets.UTF_8), body));
  }

  private static byte[] hmac(String secret, byte[] head, byte[] body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      mac.update(head);
      mac.update(body);
      return mac.doFinal();
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is not available", e);
    }
  }

  private static String hex(byte[] b) {
    StringBuilder s = new StringBuilder(b.length * 2);
    for (byte x : b) {
      s.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
    }
    return s.toString();
  }

  // ---------------------------------------------------------------- what Slack says

  private HttpReply event(TriggerHost<Config> host, Config c, JsonNode json) {
    String kind = json.path("type").asString("");
    switch (kind) {
      case "url_verification" -> {
        String challenge = json.path("challenge").asString("");
        host.log().info("Slack checked this address (url_verification): answered");
        return HttpReply.json(200, SlackApi.F.objectNode().put("challenge", challenge));
      }
      case "app_rate_limited" -> {
        host.log()
            .warn(
                "Slack says it stopped sending this app's events for a minute because the app got"
                    + " more than 30,000 an hour (minute_rate_limited "
                    + json.path("minute_rate_limited").asString("")
                    + "): events in that time are lost; narrow the app's event subscriptions");
        return HttpReply.status(200);
      }
      case "event_callback" -> {
        return callback(host, c, json);
      }
      default -> {
        unusable.add(host, "a signed request of the kind '" + Support.cut(kind, 40) + "', which this node does not take");
        return HttpReply.text(400, "Not an event Slack In takes.");
      }
    }
  }

  private HttpReply callback(TriggerHost<Config> host, Config c, JsonNode json) {
    JsonNode e = json.path("event");
    String kind = e.path("type").asString("");
    String id = json.path("event_id").asString("");
    List<String> wanted = c.events() == null ? KINDS : c.events();
    String drop = null;
    if (!wanted.contains(kind)) {
      drop = "an event of the kind " + Support.cut(kind, 40) + " that is not among Events";
    } else if (kind.equals("message") && !saying(e)) {
      drop = "a change to a Slack message (" + e.path("subtype").asString("") + ")";
    } else if (isOwn(e, json)) {
      drop = "the bot's own Slack message";
    } else if (!Boolean.TRUE.equals(c.includeBots())
        && (!e.path("bot_id").asString("").isEmpty()
            || e.path("subtype").asString("").equals("bot_message"))) {
      drop = "a Slack message from another bot";
    } else if (!channelAllowed(c, e)) {
      drop = "an event from a channel not in Allowed channels";
    }
    if (drop != null) {
      dropped.add(host, drop);
      return HttpReply.status(200);
    }
    if (!id.isEmpty() && !seen.claim(id)) {
      host.log().info("Slack sent event " + id + " again: it was already taken, so it is not sent twice");
      return HttpReply.status(200);
    }
    String slackMessage = e.path("channel").asString("") + "/" + e.path("ts").asString("");
    boolean keyed = !e.path("ts").asString("").isEmpty();
    if (keyed && !said.claim(slackMessage)) {
      return HttpReply.status(200); // the same Slack message, heard as the other kind: sent once
    }
    boolean sent = false;
    try {
      ObjectNode p = payload(json, e);
      p.put("mentioned", kind.equals("app_mention") || mentionsBot(e, json));
      host.emit("out", host.newMessage(p));
      sent = true;
    } finally {
      if (!sent) {
        if (!id.isEmpty()) {
          seen.release(id); // refused (busy, disabled): Slack sends it again
        }
        if (keyed) {
          said.release(slackMessage);
        }
      }
    }
    return HttpReply.status(200);
  }

  /** Whether a message event is somebody saying something (not an edit, a delete, a join ...). */
  private static boolean saying(JsonNode e) {
    String sub = e.path("subtype").asString("");
    return sub.isEmpty() || SAYINGS.contains(sub);
  }

  private boolean isOwn(JsonNode e, JsonNode json) {
    String user = e.path("user").asString("");
    String bot = e.path("bot_id").asString("");
    if (!user.isEmpty() && user.equals(ownUser)) {
      return true;
    }
    if (!bot.isEmpty() && bot.equals(ownBot)) {
      return true;
    }
    if (!user.isEmpty()) {
      for (JsonNode a : json.path("authorizations")) {
        if (a.path("is_bot").asBoolean(false) && user.equals(a.path("user_id").asString(""))) {
          return true;
        }
      }
    }
    return false;
  }

  /** Whether the text of a Slack message mentions the bot (<@U...>). */
  private boolean mentionsBot(JsonNode e, JsonNode json) {
    String text = e.path("text").asString("");
    if (!ownUser.isEmpty() && text.contains("<@" + ownUser + ">")) {
      return true;
    }
    for (JsonNode a : json.path("authorizations")) {
      String u = a.path("user_id").asString("");
      if (a.path("is_bot").asBoolean(false) && !u.isEmpty() && text.contains("<@" + u + ">")) {
        return true;
      }
    }
    return false;
  }

  private static boolean channelAllowed(Config c, JsonNode e) {
    if (c.allowedChannels() == null) {
      return true;
    }
    Set<String> ids = new HashSet<>();
    for (String ch : c.allowedChannels()) {
      if (ch != null && !ch.isBlank()) {
        ids.add(ch.strip());
      }
    }
    return ids.isEmpty() || ids.contains(e.path("channel").asString(""));
  }

  /** The Modcron message's payload for an event: the same shape for each kind. */
  static ObjectNode payload(JsonNode json, JsonNode e) {
    ObjectNode p = SlackApi.F.objectNode();
    put(p, "eventId", json.path("event_id"));
    put(p, "eventTime", json.path("event_time"));
    put(p, "team", json.path("team_id"));
    p.put("kind", e.path("type").asString(""));
    put(p, "channel", e.path("channel"));
    put(p, "channelType", e.path("channel_type"));
    put(p, "user", e.path("user"));
    p.put("text", e.path("text").asString(""));
    put(p, "ts", e.path("ts"));
    put(p, "threadTs", e.path("thread_ts"));
    put(p, "subtype", e.path("subtype"));
    put(p, "botId", e.path("bot_id"));
    if (e.path("files").isArray() && !e.path("files").isEmpty()) {
      var files = p.putArray("files");
      for (JsonNode f : e.path("files")) {
        ObjectNode r = files.addObject();
        put(r, "id", f.path("id"));
        put(r, "name", f.path("name"));
        put(r, "mimetype", f.path("mimetype"));
        put(r, "filetype", f.path("filetype"));
        put(r, "size", f.path("size"));
      }
    }
    if (e.path("blocks").isArray()) {
      p.set("blocks", e.path("blocks"));
    }
    return p;
  }

  private static void put(ObjectNode to, String name, JsonNode value) {
    if (value != null && !value.isMissingNode() && !value.isNull()) {
      to.set(name, value);
    }
  }

  // ---------------------------------------------------------------- small helpers

  /** The event ids taken, the newest 5,000: a repeat is recognised by being in it. */
  static final class Seen {
    private final int most;
    private final LinkedHashMap<String, Boolean> ids =
        new LinkedHashMap<>() {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > most;
          }
        };

    Seen(int most) {
      this.most = most;
    }

    /** True if the id was new (now claimed); false if it was taken or is being taken. */
    synchronized boolean claim(String id) {
      return ids.putIfAbsent(id, Boolean.TRUE) == null;
    }

    synchronized void release(String id) {
      ids.remove(id);
    }
  }

  /**
   * A count of things set aside, told to the node log at most once in ten seconds (and the first
   * ones at once), so a flood of them is one line, not a flood.
   */
  static final class Counted {
    private final String what;
    private final AtomicLong total = new AtomicLong();
    private long told;
    private long lastNanos = System.nanoTime() - 60_000_000_000L;

    Counted(String what) {
      this.what = what;
    }

    void add(TriggerHost<?> host, String reason) {
      long n = total.incrementAndGet();
      long now = System.nanoTime();
      synchronized (this) {
        if (now - lastNanos < 10_000_000_000L) {
          return;
        }
        lastNanos = now;
        long more = n - told;
        told = n;
        host.log().warn(what + ": " + n + " so far; the latest, " + reason + (more > 1 ? " (" + more + " since the last line)" : ""));
      }
    }

    void flush(TriggerHost<?> host) {
      long n = total.get();
      synchronized (this) {
        if (n > told) {
          told = n;
          host.log().info(what + ": " + n + " in all");
        }
      }
    }
  }
}
