// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.kit.FlowBusy;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Discord In: Discord's interactions endpoint. Discord sends each slash command, button press,
 * menu choice or form a person makes to a public address, signed with the application's key. This
 * node listens on that address, checks the signature (a request that fails it is refused 401, as
 * Discord requires), answers Discord's PING, and sends each interaction into the flow as one
 * Modcron message. Discord wants an answer within 3 seconds, so the node answers at once with
 * "thinking" (deferred); the flow's Discord node sends the real answer as a follow-up.
 */
@NodeType(
    id = "discord-in",
    name = "Discord In",
    category = "messaging",
    icon = "brand-discord",
    takesOutsideInput = true,
    description =
        "Receives what people do with a Discord application: slash commands, buttons and menus on"
            + " its Discord messages, and forms, as one Modcron message each, in the same shape (the"
            + " command's name and options, the person, the server and channel). Discord sends them"
            + " to the application's Interactions Endpoint URL, which is this node's address: it"
            + " must be reachable from the internet over https. Every request is checked against"
            + " the application's public key (Ed25519, and a timestamp within 5 minutes); one that"
            + " fails is refused 401 and counted in the node log, and Discord's own PING is"
            + " answered at once. Discord wants an answer within 3 seconds, so the node answers"
            + " 'thinking' itself (a button press is acknowledged silently) and the flow answers"
            + " with the Discord node set to send by interaction, using payload.token (valid for"
            + " 15 minutes). Autocomplete requests are answered with no choices and not sent into"
            + " the flow. Anyone who can use the application's commands can reach the flow: name"
            + " the servers it may hear in Allowed servers before it acts on commands. When the"
            + " flow is backed up, the server makes an interaction wait for room or refuses it."
            + " A refused one is not taken, Discord tells the person that the application did"
            + " not answer, and the node log says so, at most once in ten seconds."
            + Help.NO_GATEWAY
            + Help.NOT_TRIED)
public class DiscordIn implements TriggerNode<DiscordIn.Config> {

  static final String COMMAND = "command";
  static final String COMPONENT = "button or menu";
  static final String MODAL = "form";

  /** How far a request's timestamp may be from now. */
  static final Duration WINDOW = Duration.ofMinutes(5);

  /** The largest request taken: an interaction is a few KiB, a form with long answers some tens. */
  static final int MAX_BODY = 1024 * 1024;

  /** Refusals logged one by one before only every hundredth is. */
  static final int LOGGED = 10;

  public record Config(
      @Field(
              label = "Application",
              kind = FieldKind.SERVICE,
              serviceType = "discord-app",
              required = true,
              help =
                  "The Discord application service: it holds the application's public key, which"
                      + " every request is checked against.")
          String app,
      @Field(
              label = "Path",
              kind = FieldKind.TEXT,
              required = true,
              defaultValue = "\"/discord\"",
              help =
                  "The path of the endpoint, for example /discord. On the default listener the"
                      + " address is /hooks/<namespace id><path>; on any other listener it is the"
                      + " whole path. Put the whole address your server is reached at from the"
                      + " internet (https, port 443 or another Discord allows) in the application's"
                      + " Interactions Endpoint URL, in General Information in the Developer"
                      + " Portal. Discord checks it when you save, so deploy the flow first.")
          String path,
      @Field(
              label = "Listener",
              kind = FieldKind.LISTENER,
              pathField = "path",
              help =
                  "Which HTTP listener for flows receives the requests. Empty is the standard one:"
                      + " http://<host>:8081/hooks/<namespace id><path>, which a proxy that does"
                      + " https must forward. Any other listener (a server setting) is reached at"
                      + " its own port, with the path as the whole address path.")
          String listener,
      @Field(
              label = "Hear",
              kind = FieldKind.MULTISELECT,
              options = {COMMAND, COMPONENT, MODAL},
              defaultValue = "[\"" + COMMAND + "\",\"" + COMPONENT + "\",\"" + MODAL + "\"]",
              required = true,
              help =
                  "What to receive. command: a slash command (or a command from a right-click menu)."
                      + " button or menu: a press on a button or a choice in a menu of a Discord message"
                      + " the application sent. form: a form (modal) the person filled in. Others"
                      + " are told in words that this is not handled.")
          List<String> hear,
      @Field(
              label = "Allowed servers",
              kind = FieldKind.LIST,
              help =
                  "Optional. The IDs of the servers to hear. Interactions from any other server"
                      + " (and private chats) are answered 'not available here' and counted in"
                      + " the node log. Empty hears every server the application is in. Anyone who"
                      + " can use the application's commands reaches the flow, so name the"
                      + " servers here for any flow that acts on commands.")
          List<String> allowedServers,
      @Field(
              label = "Answer only the person",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              help =
                  "On: the 'thinking' of a command, and so the answer that replaces it, is shown"
                      + " only to the person who used the command. Discord decides this with the"
                      + " first answer, so it cannot be changed later.")
          Boolean ephemeral) {}

  private Registration registration;
  private final AtomicLong refused = new AtomicLong();
  /** The flow refused an interaction: at most one log line in ten seconds, with a count. */
  private final FlowBusy busy = new FlowBusy();
  private final AtomicLong notHeard = new AtomicLong();
  private volatile boolean alarmRaised;

  @Override
  public void start(TriggerHost<Config> host) {
    Config c = host.config();
    registration =
        host.http(listenerOf(c.listener()))
            .listen("POST", normalise(c.path()), (request, reply) -> handle(host, request, reply));
    try {
      key(host); // said at once if the service is wrong; each request says it too
    } catch (NodeError e) {
      host.alarm(e.getMessage());
      alarmRaised = true;
      host.log().error(e.getMessage());
    }
  }

  @Override
  public void stop(TriggerHost<Config> host) {
    if (registration != null) {
      registration.close();
      registration = null;
    }
  }

  /** The public key as the service has it now: a key changed on the service is used from the next request. */
  private static byte[] key(TriggerHost<Config> host) throws NodeError {
    String name = host.config().app();
    if (Support.blank(name)) {
      throw new NodeError("Choose a Discord application service");
    }
    DiscordApp app = host.service(name, DiscordApp.class);
    if (app == null) {
      throw new NodeError("There is no Discord application service named '" + name + "'");
    }
    return app.key(name);
  }

  private void handle(TriggerHost<Config> host, HttpRequest request, PendingReply reply) {
    byte[] key;
    try {
      key = key(host);
    } catch (NodeError e) {
      host.alarm(e.getMessage());
      alarmRaised = true;
      reply.send(HttpReply.text(503, "This endpoint is not set up.")); // the reason is for the alarm, not for a caller who has not signed
      return;
    }
    if (alarmRaised) {
      alarmRaised = false;
      host.clearAlarm(); // the service has a usable key now
    }
    byte[] raw = request.body();
    if (raw.length > MAX_BODY) {
      refuse(host, reply, 413, "is " + Support.mib(raw.length) + ", over the " + Support.mib(MAX_BODY) + " taken");
      return;
    }
    String signature = request.header("x-signature-ed25519");
    String stamp = request.header("x-signature-timestamp");
    if (signature == null || stamp == null) {
      refuse(host, reply, 401, "has no signature headers (x-signature-ed25519 and x-signature-timestamp)");
      return;
    }
    if (!Signature.valid(key, stamp, raw, signature)) {
      refuse(host, reply, 401, "is not signed with this application's key");
      return;
    }
    if (!fresh(stamp, host.now())) {
      refuse(host, reply, 401, "is signed, but its timestamp is not within 5 minutes of now (is the server's clock right?)");
      return;
    }
    // the parsed request is held under the server's working memory while it is read and sent on
    try (MemoryLease lease = host.memory().reserve(MemoryEstimate.jsonText(raw.length))) {
      JsonNode body;
      try {
        body = Api.JSON.readTree(raw);
      } catch (RuntimeException e) {
        reply.send(HttpReply.text(400, "The body is not JSON."));
        return;
      }
      int type = body.path("type").asInt(0);
      switch (type) {
        case 1 -> reply.send(HttpReply.json(200, Support.F.objectNode().put("type", 1)));
        case 4 -> {
          ObjectNode none = Support.F.objectNode().put("type", 8);
          none.putObject("data").putArray("choices");
          reply.send(HttpReply.json(200, none));
        }
        case 2, 3, 5 -> interaction(host, body, type, reply);
        default -> reply.send(HttpReply.text(400, "Unknown interaction type " + type + "."));
      }
    } catch (Overloaded e) {
      host.log().warn("The server has no working memory for an interaction now: it was not taken, and Discord shows its person that the application did not answer");
      reply.send(HttpReply.text(503, "The server is busy."));
    }
  }

  private void refuse(TriggerHost<Config> host, PendingReply reply, int status, String why) {
    long n = refused.incrementAndGet();
    if (n <= LOGGED || n % 100 == 0) {
      host.log().warn("Refused a request: it " + why + " (" + n + " refused so far)");
    }
    reply.send(HttpReply.text(status, status == 413 ? "Too large." : "Invalid request signature."));
  }

  static boolean fresh(String stamp, Instant now) {
    try {
      long at = Long.parseLong(stamp.strip());
      return Math.abs(now.getEpochSecond() - at) <= WINDOW.toSeconds();
    } catch (NumberFormatException e) {
      return false;
    }
  }

  private void interaction(TriggerHost<Config> host, JsonNode body, int type, PendingReply reply) {
    Config c = host.config();
    String kind = type == 2 ? COMMAND : type == 3 ? COMPONENT : MODAL;
    List<String> hear = c.hear() == null || c.hear().isEmpty() ? List.of(COMMAND, COMPONENT, MODAL) : c.hear();
    String guild = body.path("guild_id").asString("");
    boolean serverOk =
        c.allowedServers() == null
            || c.allowedServers().isEmpty()
            || c.allowedServers().stream().anyMatch(s -> s != null && s.strip().equals(guild));
    if (!hear.contains(kind) || !serverOk) {
      long n = notHeard.incrementAndGet();
      if (n <= LOGGED || n % 100 == 0) {
        host.log()
            .info(
                "Did not pass on a "
                    + kind
                    + (hear.contains(kind) ? " from a server that is not allowed" : " (not in Hear)")
                    + " (" + n + " so far)");
      }
      ObjectNode answer = Support.F.objectNode().put("type", 4);
      answer
          .putObject("data")
          .put("content", "This is not available here.")
          .put("flags", 64);
      reply.send(HttpReply.json(200, answer));
      return;
    }
    try {
      Message message = host.newMessage(describe(body, kind));
      host.emit("out", message);
    } catch (Overloaded e) {
      busy.note(host.log(), e);
      reply.send(HttpReply.text(503, "The flow is busy."));
      return;
    } catch (TriggerDisabled e) {
      reply.send(HttpReply.text(503, "Unavailable."));
      return;
    }
    ObjectNode answer = Support.F.objectNode();
    if (type == 3) {
      answer.put("type", 6); // a button press or menu choice: acknowledged, nothing shown
    } else {
      answer.put("type", 5); // thinking; the flow's follow-up replaces it
      if (Boolean.TRUE.equals(c.ephemeral())) {
        answer.putObject("data").put("flags", 64);
      }
    }
    reply.send(HttpReply.json(200, answer));
  }

  /** The payload of the Modcron message for one interaction. */
  static ObjectNode describe(JsonNode i, String kind) {
    ObjectNode p = Support.F.objectNode();
    p.put("interactionId", i.path("id").asString(""));
    p.put("applicationId", i.path("application_id").asString(""));
    p.put("token", i.path("token").asString(""));
    p.put("kind", kind);
    JsonNode data = i.path("data");
    if (kind.equals(COMMAND)) {
      p.put("commandType", data.path("type").asInt(1));
      p.put("name", data.path("name").asString(""));
      List<String> path = new ArrayList<>();
      ObjectNode options = p.putObject("options");
      walk(data.path("options"), path, options);
      p.put("subcommand", String.join(" ", path));
      if (data.has("target_id")) {
        p.put("targetId", data.path("target_id").asString(""));
      }
    } else if (kind.equals(COMPONENT)) {
      p.put("customId", data.path("custom_id").asString(""));
      p.put("componentType", data.path("component_type").asInt(0));
      p.set("values", data.path("values").isArray() ? data.path("values") : Support.F.arrayNode());
    } else {
      p.put("customId", data.path("custom_id").asString(""));
      ObjectNode fields = p.putObject("fields");
      for (JsonNode row : data.path("components")) {
        for (JsonNode part : row.path("components")) {
          if (part.has("custom_id")) {
            fields.put(part.path("custom_id").asString(""), part.path("value").asString(""));
          }
        }
      }
    }
    p.put("guildId", i.path("guild_id").asString(""));
    p.put("channelId", i.path("channel_id").asString(i.path("channel").path("id").asString("")));
    JsonNode member = i.path("member");
    JsonNode user = member.has("user") ? member.path("user") : i.path("user");
    ObjectNode u = p.putObject("user");
    u.put("id", user.path("id").asString(""));
    u.put("username", user.path("username").asString(""));
    u.put("globalName", user.path("global_name").asString(""));
    p.set("memberRoles", member.path("roles").isArray() ? member.path("roles") : Support.F.arrayNode());
    p.put("locale", i.path("locale").asString(""));
    if (i.path("message").has("id")) {
      p.put("messageId", i.path("message").path("id").asString(""));
    }
    p.set("data", data.isMissingNode() ? Support.F.objectNode() : data);
    return p;
  }

  /** Subcommand names go to {@code path}; the options' values to {@code out} by name. */
  private static void walk(JsonNode options, List<String> path, ObjectNode out) {
    for (JsonNode o : options) {
      int t = o.path("type").asInt(0);
      if (t == 1 || t == 2) {
        path.add(o.path("name").asString(""));
        walk(o.path("options"), path, out);
      } else {
        out.set(o.path("name").asString(""), o.path("value"));
      }
    }
  }

  static String listenerOf(String listener) {
    return listener == null || listener.isBlank() ? "default" : listener.strip();
  }

  static String normalise(String path) {
    String p = path == null ? "" : path.strip();
    return p.startsWith("/") ? p : "/" + p;
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.app())) {
      problems.add(Problem.error("app", "Choose a Discord application service."));
    }
    if (Support.blank(c.path())) {
      problems.add(Problem.error("path", "A path is required."));
    } else if (c.path().strip().contains(" ") || c.path().contains("?")) {
      problems.add(Problem.error("path", "A path has no spaces or query string."));
    } else if (draft != null) {
      String mine = listenerOf(c.listener());
      for (JsonNode other : draft.otherConfigs("discord-in")) {
        JsonNode l = other.get("listener");
        JsonNode p = other.get("path");
        if (p != null
            && p.isString()
            && mine.equals(listenerOf(l == null || l.isNull() ? null : l.asString()))
            && normalise(p.asString()).equals(normalise(c.path()))) {
          problems.add(
              Problem.error(
                  "path",
                  "The path "
                      + normalise(c.path())
                      + " is already used by another Discord In node. Paths are unique in a namespace."));
          break;
        }
      }
    }
    if (c.hear() != null) {
      for (String h : c.hear()) {
        if (!List.of(COMMAND, COMPONENT, MODAL).contains(h)) {
          problems.add(Problem.error("hear", "'" + h + "' is not one of " + COMMAND + ", " + COMPONENT + ", " + MODAL + "."));
        }
      }
    }
    if (c.allowedServers() != null) {
      for (String s : c.allowedServers()) {
        if (s == null || !s.strip().matches("[0-9]{1,25}")) {
          problems.add(Problem.error("allowedServers", "'" + s + "' is not a server ID (a long number)."));
        }
      }
    }
    return problems;
  }
}
