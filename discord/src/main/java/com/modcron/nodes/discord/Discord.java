// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitHttp;
import com.modcron.kit.Multipart;
import com.modcron.kit.Why;
import com.modcron.node.Attachment;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Discord: sends, edits or deletes one Discord message for each Modcron message, by a webhook, as
 * a bot, or as the answer to an interaction that Discord In received. Each is made once: once a
 * send may have reached Discord it is never sent again (Discord has no way to tell a repeat), so a
 * lost answer is an error that says it may or may not have been sent. A 429 (Discord did nothing)
 * is waited out and tried again.
 */
@NodeType(
    id = "discord",
    name = "Discord",
    category = "messaging",
    icon = "brand-discord",
    simulateSafe = true,
    description =
        "Sends to Discord for each Modcron message: send message, edit message or delete message,"
            + " by a webhook (a URL for one channel), as a bot (into any channel it can write in),"
            + " or as the answer to an interaction that Discord In received (the follow-up to its"
            + " 'thinking', within 15 minutes). A Discord message has text (up to 2000 characters), embeds"
            + " (up to 10) and one file. Mentions of people, roles and @everyone do not ping"
            + " anyone unless Allowed mentions says so. Discord's result, the Discord message with its id,"
            + " goes to the result path. Anything Discord refuses goes to the error output in its"
            + " words, such as 'Discord answered 404: Unknown Channel (10003)'. A send is never"
            + " repeated once it may have reached Discord: if the answer is lost, the error says"
            + " it may or may not have been carried out. Discord's rate limits are kept: the node"
            + " waits for a bucket that is used up (up to 60 s), and a 429 is waited out as Discord"
            + " asks and tried again. When simulated nothing is sent: the result shows what would"
            + " be sent. Only Discord messages are sent; reactions, threads and the Gateway are not part of"
            + " version 1."
            + Help.NOT_TRIED)
public class Discord implements ProcessNode<Discord.Config> {

  /** Where the result goes when no result path is set. */
  static final String RESULT_PATH = "payload.discord";

  /** Discord's longest text of one message. */
  static final int MAX_CONTENT = 2000;

  static final int MAX_EMBEDS = 10;
  static final int MAX_EMBED_TOTAL = 6000;

  /** The largest embeds JSON the node reads, in characters. */
  static final int MAX_EMBEDS_JSON = 100_000;

  /**
   * The default largest file, in MiB: the most that a 128 MB server (working memory 16 MiB), busy
   * with other sends, takes through a node that keeps the file on the message (the limit test).
   */
  static final int DEFAULT_FILE_MIB = 6;

  static final String SEND = "send message";
  static final String EDIT = "edit message";
  static final String DELETE = "delete message";
  static final List<String> OPERATIONS = List.of(SEND, EDIT, DELETE);

  static final String NONE = "none";
  static final String USERS = "users and roles";
  static final String ALL = "everyone too";

  public record Config(
      @Field(
              label = "Send by",
              kind = FieldKind.SELECT,
              options = {"webhook", "bot", "interaction"},
              defaultValue = "\"webhook\"",
              required = true,
              help =
                  "webhook: post to the one channel of a Discord webhook service, as the webhook."
                      + " bot: act as a Discord bot service in any channel it can write in."
                      + " interaction: answer a slash command, button or form that Discord In"
                      + " received, using its payload.token (the answer is a follow-up, and"
                      + " Discord In has already shown 'thinking'; answers are taken for 15"
                      + " minutes).")
          String via,
      @Field(
              label = "Webhook",
              kind = FieldKind.SERVICE,
              serviceType = "discord-webhook",
              showWhen = "via=webhook",
              help =
                  "The Discord webhook service: it holds the webhook URL, which is the secret."
                      + " Nodes hold no URL.")
          String webhook,
      @Field(
              label = "Bot",
              kind = FieldKind.SERVICE,
              serviceType = "discord-bot",
              showWhen = "via=bot",
              help =
                  "The Discord bot service: it holds the bot token. Nodes hold no token. The bot"
                      + " must be in the server and may write in the channel.")
          String bot,
      @Field(
              label = "Application",
              kind = FieldKind.SERVICE,
              serviceType = "discord-app",
              showWhen = "via=interaction",
              help = "The Discord application service that Discord In uses, for the API server.")
          String app,
      @Field(
              label = "Operation",
              kind = FieldKind.SELECT,
              required = true,
              options = {SEND, EDIT, DELETE},
              defaultValue = "\"" + SEND + "\"",
              help =
                  "send message: a new Discord message. edit message: change one this webhook, bot"
                      + " or interaction sent (for an interaction, an empty ID is the"
                      + " first answer, the 'thinking' made by Discord In). delete message:"
                      + " remove one.")
          String operation,
      @Field(
              label = "Channel",
              templates = true,
              defaultValue = "\"{{payload.channelId}}\"",
              showWhen = "via=bot",
              help =
                  "The channel's ID (a long number: in Discord, Copy Channel ID with developer"
                      + " mode on). The default, {{payload.channelId}}, is the channel a Discord In"
                      + " interaction came from. May use {{path}}.")
          String channel,
      @Field(
              label = "Thread",
              templates = true,
              showWhen = "via=webhook",
              help =
                  "Optional. The ID of a thread (or forum post) of the webhook's channel to send"
                      + " into. May use {{path}}.")
          String thread,
      @Field(
              label = "Discord message ID",
              templates = true,
              defaultValue = "\"{{payload.discord.id}}\"",
              showWhen = "operation=" + EDIT + "|" + DELETE,
              help =
                  "The ID of the Discord message to edit or delete. The default is the Discord message a"
                      + " Discord node before this one sent (its result's id). For an interaction"
                      + " an empty ID means the first answer. May use {{path}}.")
          String messageId,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              templates = true,
              showWhen = "operation=" + SEND + "|" + EDIT,
              help =
                  "The text of the Discord message, up to 2000 characters, with Discord's"
                      + " formatting (**bold**, links ...). May use {{path}}. Empty for an edit"
                      + " leaves the text as it is.")
          String content,
      @Field(
              label = "Embeds",
              kind = FieldKind.ROWS,
              showWhen = "operation=" + SEND + "|" + EDIT,
              help =
                  "Optional. Cards shown with the text, up to 10 in all (with Embeds as JSON)."
                      + " Each may have a title, a description, a link, a colour, an author, a"
                      + " footer, a picture, a small picture and fields.")
          List<Embed> embeds,
      @Field(
              label = "Embeds as JSON",
              kind = FieldKind.MULTILINE,
              templates = true,
              showWhen = "operation=" + SEND + "|" + EDIT,
              help =
                  "Optional. A JSON list of embeds in Discord's own shape, for what the rows above"
                      + " cannot say, such as [{\"title\":\"Hi\",\"timestamp\":\"2026-01-01T00:00:00Z\"}]."
                      + " May use {{path}}; the result must be JSON. Added after the rows.")
          String embedsJson,
      @Field(
              label = "Attachment",
              showWhen = "operation=" + SEND + "|" + EDIT,
              help =
                  "Optional. The name of the Modcron message's attachment to upload with the"
                      + " Discord message (one file).")
          String attachment,
      @Field(
              label = "Largest file (MiB)",
              kind = FieldKind.NUMBER,
              defaultValue = "6",
              showWhen = "operation=" + SEND + "|" + EDIT,
              help =
                  "The largest file uploaded, in MiB: 1 to 100. Discord's own limit depends on the"
                      + " server (10 MiB for most). The default, 6, is what the smallest Modcron"
                      + " server (128 MB) takes with other work going on; on a larger server raise"
                      + " it. A larger file is refused in words before anything is sent.")
          Integer fileLimitMib,
      @Field(
              label = "Allowed mentions",
              kind = FieldKind.SELECT,
              options = {NONE, USERS, ALL},
              defaultValue = "\"" + NONE + "\"",
              showWhen = "operation=" + SEND + "|" + EDIT,
              help =
                  "Who a mention in the text pings. none: nobody (the text still shows it)."
                      + " users and roles: people and roles named in it, but not @everyone or"
                      + " @here. everyone too: all of them. Text from outside is safest with none.")
          String mentions,
      @Field(
              label = "Reply to",
              templates = true,
              showWhen = "via=bot",
              help =
                  "Optional. The ID of a Discord message in the same channel to answer, such as"
                      + " {{payload.messageId}}. If it is gone, the answer is sent as an ordinary"
                      + " Discord message. May use {{path}}.")
          String replyTo,
      @Field(
              label = "Name",
              templates = true,
              showWhen = "via=webhook",
              help =
                  "Optional. The name to post under, instead of the webhook's own, up to 80"
                      + " characters. May use {{path}}.")
          String username,
      @Field(
              label = "Picture URL",
              templates = true,
              showWhen = "via=webhook",
              help =
                  "Optional. A link to the picture to post with, instead of the webhook's own. May"
                      + " use {{path}}.")
          String avatarUrl,
      @Field(
              label = "Only visible to the person",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "via=interaction",
              help =
                  "On: the answer is shown only to the person who used the command. Discord decides"
                      + " this with the first answer, so Discord In's own setting decides it for"
                      + " the first one.")
          Boolean ephemeral,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where Discord's result is written: the Discord message sent or edited, {deleted:"
                      + " true} for a delete. Must be under payload. When simulated, what would be"
                      + " sent.")
          String resultPath) {}

  /** One embed. */
  public record Embed(
      @Field(label = "Title", templates = true, help = "Up to 256 characters. May use {{path}}.")
          String title,
      @Field(
              label = "Description",
              kind = FieldKind.MULTILINE,
              templates = true,
              help = "Up to 4096 characters. May use {{path}}.")
          String description,
      @Field(
              label = "Link",
              templates = true,
              help = "Where the title links to. May use {{path}}.")
          String url,
      @Field(
              label = "Colour",
              templates = true,
              help =
                  "The stripe at the side: a hex colour such as #5865F2, or a whole number. May"
                      + " use {{path}}.")
          String color,
      @Field(label = "Author", templates = true, help = "A line above the title. May use {{path}}.")
          String author,
      @Field(label = "Footer", templates = true, help = "A line below. May use {{path}}.")
          String footer,
      @Field(
              label = "Picture URL",
              templates = true,
              help = "A big picture, by its link. May use {{path}}.")
          String imageUrl,
      @Field(
              label = "Small picture URL",
              templates = true,
              help = "A small picture at the corner, by its link. May use {{path}}.")
          String thumbnailUrl,
      @Field(
              label = "Fields",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "Up to 25, one for each line, written name | value, or name | value | inline to"
                      + " put it beside the one before. May use {{path}}.")
          String fields) {}

  private final Limits limits = new Limits();
  private volatile KitHttp keep;
  private volatile boolean alarmRaised;

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    keep = Api.keep(host);
    check(host);
  }

  @Override
  public void stop(NodeHost<Config> host) {
    KitHttp k = keep;
    keep = null;
    if (k != null) {
      k.close();
    }
  }

  /**
   * Checks the webhook or the bot token once, as the node starts (also when simulated: it changes
   * nothing), and writes who it is to the node log. A refused one raises the alarm; a Discord that
   * cannot be reached now is only logged, and each send says so itself. A service that is missing
   * or wrong raises the alarm too: each Modcron message then goes to the error output saying so.
   */
  private void check(NodeHost<Config> host) {
    Config c = host.config();
    Api.Via via = Api.Via.of(Support.blank(c.via()) ? "webhook" : c.via());
    if (via == null || via == Api.Via.INTERACTION) {
      return;
    }
    try (Api api =
        via == Api.Via.WEBHOOK
            ? Api.webhook(host, c.webhook(), limits)
            : Api.bot(host, c.bot(), "0", limits)) {
      JsonNode me = api.self();
      host.log()
          .info(
              via == Api.Via.WEBHOOK
                  ? "Posting as the Discord webhook '" + me.path("name").asString("") + "'"
                  : "Acting as the Discord bot " + me.path("username").asString(""));
    } catch (CallFailed f) {
      if (f.kind() == CallFailed.Kind.SIGN_IN_REFUSED
          || (via == Api.Via.WEBHOOK && f.status() == 404)) {
        String text =
            "Discord refused the "
                + (via == Api.Via.WEBHOOK ? "webhook of the service '" + c.webhook() : "token of the service '" + c.bot())
                + "' ("
                + f.getMessage()
                + ")";
        host.alarm(text);
        alarmRaised = true;
        host.log().error(text);
      } else {
        host.log().warn("Could not check with Discord now: " + f.getMessage());
      }
    } catch (NodeError e) {
      host.alarm(e.getMessage());
      alarmRaised = true;
      host.log().error(e.getMessage());
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? SEND : c.operation();
    Api.Via via = Api.Via.of(Support.blank(c.via()) ? "webhook" : c.via());
    if (via == null) {
      throw new NodeError("Unknown way to send '" + c.via() + "': choose webhook, bot or interaction");
    }
    String channel = via == Api.Via.BOT ? Support.required(c.channel(), in, "channel") : null;
    if (channel != null && !channel.matches("[0-9]{1,25}")) {
      throw new NodeError(
          "The channel must be the channel's ID, a long number, not '" + Support.cut(channel, 40) + "'");
    }
    String thread = Support.text(c.thread(), in);
    if (!thread.isEmpty() && !thread.matches("[0-9]{1,25}")) {
      throw new NodeError("The thread must be a thread's ID, a long number, not '" + Support.cut(thread, 40) + "'");
    }
    // Everything is read and checked before the first call: nothing is sent for a refused text.
    Plan plan = switch (op) {
      case SEND -> plan(in, c, via, true);
      case EDIT -> plan(in, c, via, false);
      case DELETE -> null;
      default -> throw new NodeError("Unknown operation '" + op + "'");
    };
    String id = op.equals(SEND) ? null : messageId(in, c, via);
    if (host.simulating()) {
      ObjectNode p = Support.F.objectNode();
      p.put("simulated", true);
      p.put("operation", op);
      p.put("via", via.word);
      if (channel != null) {
        p.put("channel", channel);
      }
      if (id != null) {
        p.put("messageId", id);
      }
      if (plan != null) {
        p.set("body", plan.body);
        if (plan.attachment != null) {
          p.put("attachment", plan.name);
          p.put("size", plan.attachment.size());
        }
      }
      host.log().info("Simulated: would " + op + " by " + via.word + "; nothing was sent");
      return Outputs.to("out", Support.write(in, c.resultPath(), p));
    }
    String interaction =
        via == Api.Via.INTERACTION ? Support.text("{{payload.token}}", in) : null;
    String applicationId =
        via == Api.Via.INTERACTION ? Support.text("{{payload.applicationId}}", in) : null;
    try (Api api =
        switch (via) {
          case WEBHOOK -> Api.webhook(host, c.webhook(), limits);
          case BOT -> Api.bot(host, c.bot(), channel, limits);
          case INTERACTION -> Api.interaction(host, c.app(), applicationId, interaction, limits);
        }) {
      JsonNode result =
          switch (op) {
            case SEND -> api.create(plan.payload(), thread);
            case EDIT -> api.edit(id, plan.payload(), thread);
            default -> {
              api.delete(id, thread);
              yield Support.F.objectNode().put("deleted", true).put("id", id);
            }
          };
      if (alarmRaised) {
        alarmRaised = false;
        host.clearAlarm(); // Discord took it after all
      }
      return Outputs.to("out", Support.write(in, c.resultPath(), result));
    }
  }

  private static String messageId(Message in, Config c, Api.Via via) throws NodeError {
    String id = Support.text(c.messageId(), in);
    if (id.isEmpty()) {
      if (via == Api.Via.INTERACTION) {
        return "@original";
      }
      throw new NodeError("There is no message ID" + (Support.blank(c.messageId()) ? "" : " (" + c.messageId().strip() + " is empty)"));
    }
    if (!id.equals("@original") && !id.matches("[0-9]{1,25}")) {
      throw new NodeError("The message ID must be a long number, not '" + Support.cut(id, 40) + "'");
    }
    if (id.equals("@original") && via != Api.Via.INTERACTION) {
      throw new NodeError("'@original' is the first answer to an interaction: it is only for sending by interaction");
    }
    return id;
  }

  // ---------------------------------------------------------------- what to send

  /** What one send or edit is made of. */
  private static final class Plan {
    final ObjectNode body;
    final Attachment attachment;
    final String name;

    Plan(ObjectNode body, Attachment attachment, String name) {
      this.body = body;
      this.attachment = attachment;
      this.name = name;
    }

    /** The JSON body, or the form with the file (streamed from the attachment as it is sent). */
    Object payload() {
      if (attachment == null) {
        return body;
      }
      return Multipart.form().field("payload_json", body.toString()).file("files[0]", name, attachment);
    }
  }

  private Plan plan(Message in, Config c, Api.Via via, boolean sending) throws NodeError {
    ObjectNode body = Support.F.objectNode();
    String content = Support.render(c.content(), in);
    if (content.length() > MAX_CONTENT) {
      throw new NodeError(
          "The text is "
              + content.length()
              + " characters; Discord takes at most "
              + MAX_CONTENT
              + " in one Discord message. Shorten it, or send it in parts");
    }
    if (!content.isBlank()) {
      body.put("content", content);
    }
    ArrayNode embeds = Embeds.build(c.embeds(), c.embedsJson(), in);
    if (!embeds.isEmpty()) {
      body.set("embeds", embeds);
    }
    String name = Support.blank(c.attachment()) ? "" : c.attachment().strip();
    Attachment att = null;
    if (!name.isEmpty()) {
      att = in.attachments().get(name);
      if (att == null) {
        throw new NodeError(
            "The Modcron message has no attachment named '"
                + name
                + "'"
                + (in.attachments().isEmpty()
                    ? " (it has none)"
                    : " (it has " + String.join(", ", in.attachments().keySet()) + ")"));
      }
      long max = fileLimit(c);
      if (att.size() > max) {
        throw new NodeError(
            "The attachment '"
                + name
                + "' is "
                + Support.mib(att.size())
                + "; this node uploads at most "
                + Support.mib(max)
                + " (Largest file)");
      }
      ArrayNode list = body.putArray("attachments");
      list.addObject().put("id", 0).put("filename", name);
    }
    if (sending && content.isBlank() && embeds.isEmpty() && att == null) {
      throw new NodeError("There is nothing to send: give a text, an embed or an attachment");
    }
    if (!sending && content.isBlank() && embeds.isEmpty() && att == null) {
      throw new NodeError("There is nothing to change: give a new text, embeds or an attachment");
    }
    body.set("allowed_mentions", mentions(c.mentions()));
    if (via == Api.Via.WEBHOOK && sending) {
      String user = Support.text(c.username(), in);
      if (user.length() > 80) {
        throw new NodeError("The name is " + user.length() + " characters; Discord takes at most 80");
      }
      if (!user.isEmpty()) {
        body.put("username", user);
      }
      String avatar = Support.text(c.avatarUrl(), in);
      if (!avatar.isEmpty()) {
        body.put("avatar_url", avatar);
      }
    }
    if (via == Api.Via.BOT && sending) {
      String reply = Support.text(c.replyTo(), in);
      if (!reply.isEmpty()) {
        if (!reply.matches("[0-9]{1,25}")) {
          throw new NodeError("The message to reply to must be a message ID, a long number, not '" + Support.cut(reply, 40) + "'");
        }
        ObjectNode ref = body.putObject("message_reference");
        ref.put("message_id", reply);
        ref.put("fail_if_not_exists", false);
      }
    }
    if (via == Api.Via.INTERACTION && sending && Boolean.TRUE.equals(c.ephemeral())) {
      body.put("flags", 64);
    }
    return new Plan(body, att, name);
  }

  static long fileLimit(Config c) {
    int mib = c.fileLimitMib() == null ? DEFAULT_FILE_MIB : c.fileLimitMib();
    return (long) Math.max(1, Math.min(100, mib)) * 1024 * 1024;
  }

  static ObjectNode mentions(String how) {
    ObjectNode m = Support.F.objectNode();
    ArrayNode parse = m.putArray("parse");
    if (USERS.equals(how)) {
      parse.add("users").add("roles");
    } else if (ALL.equals(how)) {
      parse.add("users").add("roles").add("everyone");
    }
    return m;
  }

  // ---------------------------------------------------------------- validation

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    String op = Support.blank(c.operation()) ? SEND : c.operation();
    if (!OPERATIONS.contains(op)) {
      problems.add(Problem.error("operation", "Choose one of " + String.join(", ", OPERATIONS)));
      return problems;
    }
    String word = Support.blank(c.via()) ? "webhook" : c.via();
    Api.Via via = Api.Via.of(word);
    if (via == null) {
      problems.add(Problem.error("via", "Choose webhook, bot or interaction."));
      return problems;
    }
    switch (via) {
      case WEBHOOK -> {
        if (Support.blank(c.webhook())) {
          problems.add(Problem.error("webhook", "Choose a Discord webhook service."));
        }
      }
      case BOT -> {
        if (Support.blank(c.bot())) {
          problems.add(Problem.error("bot", "Choose a Discord bot service."));
        }
        if (Support.blank(c.channel())) {
          problems.add(Problem.error("channel", "Give the channel's ID, or a {{path}} to it."));
        }
      }
      case INTERACTION -> {
        if (Support.blank(c.app())) {
          problems.add(Problem.error("app", "Choose a Discord application service."));
        }
      }
    }
    Support.checkTemplate("channel", c.channel(), problems);
    Support.checkTemplate("thread", c.thread(), problems);
    Support.checkTemplate("messageId", c.messageId(), problems);
    Support.checkTemplate("content", c.content(), problems);
    Support.checkTemplate("embedsJson", c.embedsJson(), problems);
    Support.checkTemplate("replyTo", c.replyTo(), problems);
    Support.checkTemplate("username", c.username(), problems);
    Support.checkTemplate("avatarUrl", c.avatarUrl(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    if (!Support.blank(c.mentions()) && !List.of(NONE, USERS, ALL).contains(c.mentions())) {
      problems.add(Problem.error("mentions", "Choose none, " + USERS + " or " + ALL + "."));
    }
    if (op.equals(DELETE)) {
      if (via != Api.Via.INTERACTION && Support.blank(c.messageId())) {
        problems.add(Problem.error("messageId", "Give the ID of the message to delete."));
      }
      return problems;
    }
    if (op.equals(EDIT) && via != Api.Via.INTERACTION && Support.blank(c.messageId())) {
      problems.add(Problem.error("messageId", "Give the ID of the message to edit."));
    }
    boolean nothing =
        Support.blank(c.content())
            && (c.embeds() == null || c.embeds().isEmpty())
            && Support.blank(c.embedsJson())
            && Support.blank(c.attachment());
    if (nothing) {
      problems.add(Problem.error("content", "Give a text, an embed or an attachment."));
    }
    if (!Support.blank(c.content())
        && !c.content().contains("{{")
        && c.content().length() > MAX_CONTENT) {
      problems.add(
          Problem.error(
              "content",
              "The text is "
                  + c.content().length()
                  + " characters; Discord takes at most "
                  + MAX_CONTENT
                  + "."));
    }
    Integer mib = c.fileLimitMib();
    if (mib != null && (mib < 1 || mib > 100)) {
      problems.add(Problem.error("fileLimitMib", "From 1 to 100 MiB."));
    }
    int rows = c.embeds() == null ? 0 : c.embeds().size();
    if (rows > MAX_EMBEDS) {
      problems.add(Problem.error("embeds", "Discord takes at most " + MAX_EMBEDS + " embeds in a Discord message."));
    }
    problems.addAll(Embeds.check(c.embeds()));
    return problems;
  }

  /** For errors that name what failed without a secret. */
  static String why(Throwable e) {
    return Why.of(e);
  }
}
