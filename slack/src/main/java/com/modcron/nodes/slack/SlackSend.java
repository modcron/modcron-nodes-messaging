// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import com.modcron.kit.Why;
import com.modcron.kit.NotSetUp;
import com.modcron.node.Attachment;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Slack Send: one thing a Slack bot does per Modcron message: post a message (text and blocks, in a
 * thread if asked) or upload a file. A post is made once: once it may have reached Slack it is
 * never sent again (Slack has no way to tell a repeat), so a lost answer is an error that says it
 * may or may not have been posted. A 429 (Slack did nothing) is waited out for as long as Slack's
 * Retry-After says, and tried again.
 */
@NodeType(
    id = "slack-send",
    name = "Slack Send",
    category = "messaging",
    icon = "brand-slack",
    simulateSafe = true,
    description =
        "Does one thing as a Slack bot for each Modcron message: post a Slack message (text, Block Kit"
            + " blocks, in a thread if given the Slack message it answers) to a channel or a"
            + " person, or upload a file from an attachment. The channel defaults to"
            + " {{payload.channel}}, so Slack In followed by Slack Send answers where it was"
            + " spoken to; to reply in the thread give Thread as {{payload.ts}}. Slack's answer is"
            + " written to the result path. Anything Slack refuses goes to the error output in"
            + " plain words, such as 'The bot is not in that channel (not_in_channel): invite it"
            + " with /invite ...'. A post is never repeated once it may have reached Slack: if the"
            + " answer is lost, the error says it may or may not have been carried out. A 429 is"
            + " waited out for as long as Slack asks (up to 60 s) and tried again; a longer wait"
            + " is an error that says how long Slack asked for. When simulated nothing is posted"
            + " or uploaded: the result shows the method, the channel and the text or file that"
            + " would be sent."
            + Help.NOT_TRIED)
public class SlackSend implements ProcessNode<SlackSend.Config> {

  /** Where the result goes when no result path is set. */
  static final String RESULT_PATH = "payload.slack";

  /** Slack cuts a text at 40,000 characters; we refuse a longer one instead. */
  static final int MAX_TEXT = 40_000;

  /** Slack's most blocks in one message. */
  static final int MAX_BLOCKS = 50;

  /** Slack's largest file. */
  static final long MAX_FILE = 1_000_000_000L;

  static final String POST_MESSAGE = "post message";
  static final String UPLOAD_FILE = "upload file";
  static final List<String> OPERATIONS = List.of(POST_MESSAGE, UPLOAD_FILE);

  /** A Slack message's id: seconds, a dot, microseconds, such as 1765000000.000100. */
  static final Pattern TS = Pattern.compile("[0-9]{1,12}\\.[0-9]{1,9}");

  public record Config(
      @Field(
              label = "Bot",
              kind = FieldKind.SERVICE,
              serviceType = "slack-bot",
              required = true,
              help = Help.BOT)
          String bot,
      @Field(
              label = "Operation",
              kind = FieldKind.SELECT,
              required = true,
              options = {POST_MESSAGE, UPLOAD_FILE},
              defaultValue = "\"" + POST_MESSAGE + "\"",
              help =
                  "What to do. post message: post text and/or blocks. upload file: put a file from"
                      + " an attachment in a channel, with the text as its comment.")
          String operation,
      @Field(
              label = "Channel",
              templates = true,
              required = true,
              defaultValue = "\"{{payload.channel}}\"",
              help =
                  "Where to post: a channel's ID (C0123ABCD, or G... for a private one), or a"
                      + " person's ID (U0123ABCD) to write to them in the bot's own conversation"
                      + " with them. IDs, not names: a name can change. The default,"
                      + " {{payload.channel}}, is the channel a Slack In event came from, so the"
                      + " bot answers where it was spoken to. The bot must be in the channel (or"
                      + " the app have the chat:write.public scope for public ones). May use"
                      + " {{path}}.")
          String channel,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "The text, up to 40,000 characters (Slack shows long ones best split; the text"
                      + " is also what notifications show when there are blocks). Slack's own"
                      + " formatting (mrkdwn: *bold*, <https://example.com|a link>, <@U0123ABCD>"
                      + " to mention) applies. For upload file it is the comment under the file."
                      + " May use {{path}}.")
          String text,
      @Field(
              label = "Blocks",
              kind = FieldKind.MULTILINE,
              showWhen = "operation=" + POST_MESSAGE,
              help =
                  "Optional Block Kit layout, up to 50 blocks. Either a JSON array written here"
                      + " (starting with [), used as it is, or a path to one in the Modcron"
                      + " message, such as payload.blocks, where it may be an array or a JSON"
                      + " text. With no {{path}} inside the JSON: build it with a node before this"
                      + " one when it has to hold values, so a quote in a value cannot break it."
                      + " Give text as well: it is what notifications show.")
          String blocks,
      @Field(
              label = "Thread",
              templates = true,
              help =
                  "Optional. The id of a Slack message to reply to in its thread, such as"
                      + " {{payload.ts}} (or {{payload.threadTs}} to stay in the thread the event"
                      + " was in). Empty posts in the channel itself. May use {{path}}.")
          String threadTs,
      @Field(
              label = "Also show in the channel",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=" + POST_MESSAGE,
              help =
                  "On: a thread reply is also shown in the channel itself. Needs Thread.")
          Boolean replyBroadcast,
      @Field(
              label = "Attachment",
              showWhen = "operation=" + UPLOAD_FILE,
              help =
                  "The name of the Modcron message's attachment to upload, up to 1 GB. It is"
                      + " streamed from the attachment as it is sent, so a big file costs no more"
                      + " working memory than a small one.")
          String attachment,
      @Field(
              label = "File name",
              templates = true,
              showWhen = "operation=" + UPLOAD_FILE,
              help =
                  "The name Slack shows. Empty: the attachment's name. May use {{path}}.")
          String fileName,
      @Field(
              label = "Title",
              templates = true,
              showWhen = "operation=" + UPLOAD_FILE,
              help = "Optional. The title Slack shows above the file. May use {{path}}.")
          String title,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where Slack's answer is written: for a post the channel and the Slack message's"
                      + " ts (its id), for an upload the file's id and name. Must be under"
                      + " payload. When simulated, what would be sent.")
          String resultPath) {}

  private volatile SlackApi api;
  private volatile boolean alarmRaised;

  /**
   * Makes the bot's client and checks its token. A service that is missing or whose token is not
   * one does not stop the node: each Modcron message then goes to the error output saying so, and
   * the alarm is raised.
   */
  @Override
  public void start(NodeHost<Config> host) throws Exception {
    try {
      api = SlackApi.of(host, host.config().bot(), null);
    } catch (NotSetUp e) {
      host.statusText(e.getMessage()); // waiting for a person, nothing is wrong: no alarm
      host.log().info(SlackApi.whereIsTheToken(e.getMessage()));
      return;
    } catch (NodeError e) {
      host.alarm(e.getMessage());
      host.log().error(e.getMessage());
      return;
    }
    alarmRaised = SlackApi.check(host, host.config().bot()).alarmed();
  }

  @Override
  public void stop(NodeHost<Config> host) {
    SlackApi a = api;
    if (a != null) {
      a.close();
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? POST_MESSAGE : c.operation();
    // A token changed on the running service (a secret: no deploy, so no restart) is used from
    // this Modcron message on. The service gone, or its token not one, is said in words.
    SlackApi a = SlackApi.current(api, host, c.bot(), null);
    if (a != api) {
      boolean wasBroken = api == null;
      api = a;
      if (wasBroken) {
        host.clearAlarm();
        host.statusText(null);
      }
    }
    Message out =
        switch (op) {
          case POST_MESSAGE -> postMessage(in, host, a);
          case UPLOAD_FILE -> uploadFile(in, host, a);
          default -> throw new NodeError("Unknown operation '" + op + "'");
        };
    if (alarmRaised) {
      alarmRaised = false;
      host.clearAlarm(); // Slack took the token after all
    }
    return Outputs.to("out", out);
  }

  // ---------------------------------------------------------------- operations

  private Message postMessage(Message in, NodeHost<Config> host, SlackApi a) throws NodeError {
    Config c = host.config();
    String channel = channel(c, in);
    String text = Support.render(c.text(), in);
    ArrayNode blocks = blocks(c.blocks(), in);
    if (text.isBlank() && blocks == null) {
      throw new NodeError("There is nothing to post: give text or blocks");
    }
    if (text.length() > MAX_TEXT) {
      throw new NodeError(
          "The text is "
              + Support.count(text.length(), "character")
              + "; Slack takes at most "
              + MAX_TEXT
              + " in one post. Shorten it, or post it in parts");
    }
    String thread = thread(c, in);
    if (Boolean.TRUE.equals(c.replyBroadcast()) && thread.isEmpty()) {
      throw new NodeError("Also show in the channel needs a Thread to reply in, and there is none");
    }
    ObjectNode b = Support.F.objectNode();
    b.put("channel", channel);
    if (!text.isBlank()) {
      b.put("text", text);
    }
    if (blocks != null) {
      b.set("blocks", blocks);
    }
    if (!thread.isEmpty()) {
      b.put("thread_ts", thread);
      if (Boolean.TRUE.equals(c.replyBroadcast())) {
        b.put("reply_broadcast", true);
      }
    }
    if (a.simulating()) {
      ObjectNode p = preview("chat.postMessage", channel);
      p.put("text", text);
      if (blocks != null) {
        p.put("blocks", blocks.size());
      }
      if (!thread.isEmpty()) {
        p.put("thread", thread);
      }
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    return Support.write(in, c.resultPath(), a.write("chat.postMessage", b));
  }

  private Message uploadFile(Message in, NodeHost<Config> host, SlackApi a) throws NodeError {
    Config c = host.config();
    String channel = channel(c, in);
    String name = Support.blank(c.attachment()) ? "" : c.attachment().strip();
    if (name.isEmpty()) {
      throw new NodeError("There is no file to upload: give the name of an attachment");
    }
    Attachment att = in.attachments().get(name);
    if (att == null) {
      throw new NodeError(
          "The Modcron message has no attachment named '"
              + name
              + "'"
              + (in.attachments().isEmpty()
                  ? " (it has none)"
                  : " (it has " + String.join(", ", in.attachments().keySet()) + ")"));
    }
    if (att.size() <= 0) {
      throw new NodeError("The attachment '" + name + "' is empty: Slack does not take an empty file");
    }
    if (att.size() > MAX_FILE) {
      throw new NodeError(
          "The attachment '"
              + name
              + "' is "
              + Support.mib(att.size())
              + "; Slack takes files up to 1 GB");
    }
    String fileName = Support.text(c.fileName(), in);
    if (fileName.isEmpty()) {
      fileName = name;
    }
    String title = Support.text(c.title(), in);
    String comment = Support.render(c.text(), in);
    if (comment.length() > MAX_TEXT) {
      throw new NodeError(
          "The comment is "
              + Support.count(comment.length(), "character")
              + "; Slack takes at most "
              + MAX_TEXT);
    }
    String thread = thread(c, in);
    if (a.simulating()) {
      ObjectNode p = preview("files.uploadV2", channel);
      p.put("attachment", name);
      p.put("fileName", fileName);
      p.put("size", att.size());
      if (!title.isEmpty()) {
        p.put("title", title);
      }
      p.put("comment", comment);
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    // Three steps, each made once: Slack reserves a place for the file, the bytes go there, and
    // the file is shared. The bytes are streamed from the attachment.
    Map<String, String> reserve = new LinkedHashMap<>();
    reserve.put("filename", fileName);
    reserve.put("length", Long.toString(att.size()));
    JsonNode place;
    try {
      place = a.writeForm("files.getUploadURLExternal", reserve);
    } catch (NodeError e) {
      throw new NodeError("Nothing was uploaded: " + e.getMessage(), e);
    }
    String address = place.path("upload_url").asString("");
    String fileId = place.path("file_id").asString("");
    if (address.isEmpty() || fileId.isEmpty()) {
      throw new NodeError(
          "Nothing was uploaded: Slack did not say where to send the file (no upload_url or file_id)");
    }
    try {
      a.upload(address, att);
    } catch (NodeError e) {
      throw new NodeError(
          "The file was not shared in Slack: sending its bytes failed: " + e.getMessage(), e);
    }
    ObjectNode done = Support.F.objectNode();
    ObjectNode f = done.putArray("files").addObject();
    f.put("id", fileId);
    f.put("title", title.isEmpty() ? fileName : title);
    done.put("channel_id", channel);
    if (!comment.isBlank()) {
      done.put("initial_comment", comment);
    }
    if (!thread.isEmpty()) {
      done.put("thread_ts", thread);
    }
    try {
      return Support.write(in, c.resultPath(), a.write("files.completeUploadExternal", done));
    } catch (NodeError e) {
      throw new NodeError(
          "The file's bytes reached Slack but sharing it in the channel failed (it may or may not"
              + " be shared; it is not sent again): "
              + e.getMessage(),
          e);
    }
  }

  // ---------------------------------------------------------------- fields

  private static String channel(Config c, Message in) throws NodeError {
    String ch = Support.required(c.channel(), in, "channel");
    if (ch.chars().anyMatch(Character::isWhitespace)) {
      throw new NodeError(
          "The channel '" + Support.cut(ch, 40) + "' is not a Slack ID (it has a space in it)");
    }
    return ch;
  }

  private static String thread(Config c, Message in) throws NodeError {
    String t = Support.text(c.threadTs(), in);
    if (!t.isEmpty() && !TS.matcher(t).matches()) {
      throw new NodeError(
          "The thread '"
              + Support.cut(t, 40)
              + "' is not a Slack message's ts (seconds, a dot and digits, such as 1765000000.000100)");
    }
    return t;
  }

  /** The blocks to send: a JSON array written in the field, or one at a path; null for none. */
  static ArrayNode blocks(String field, Message in) throws NodeError {
    if (Support.blank(field)) {
      return null;
    }
    String f = field.strip();
    JsonNode v;
    if (f.startsWith("[")) {
      v = parse(f, "The blocks in the field");
    } else {
      Path path;
      try {
        path = Path.parse(f);
      } catch (IllegalArgumentException e) {
        throw new NodeError("Blocks is neither a JSON array nor a path: " + Why.of(e), e);
      }
      v = path.read(in);
      if (v == null || v.isNull()) {
        return null; // nothing there: a post of text alone
      }
      if (v.isString()) {
        v = parse(v.asString(), "The blocks at " + f);
      }
    }
    if (!v.isArray()) {
      throw new NodeError("The blocks must be a JSON array of blocks, not " + v.getNodeType().name().toLowerCase());
    }
    if (v.size() > MAX_BLOCKS) {
      throw new NodeError("There are " + v.size() + " blocks; Slack takes at most " + MAX_BLOCKS + " in one post");
    }
    return v.isEmpty() ? null : (ArrayNode) v;
  }

  private static JsonNode parse(String json, String what) throws NodeError {
    try {
      return SlackApi.JSON.readTree(json);
    } catch (RuntimeException e) {
      throw new NodeError(what + " are not valid JSON");
    }
  }

  private static ObjectNode preview(String method, String channel) {
    ObjectNode p = Support.F.objectNode();
    p.put("simulated", true);
    p.put("method", method);
    p.put("channel", channel);
    return p;
  }

  private static String simulated(ObjectNode p) {
    return "Simulated: would call "
        + p.path("method").asString()
        + " for channel "
        + p.path("channel").asString()
        + "; nothing was sent";
  }

  // ---------------------------------------------------------------- validation

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    String op = Support.blank(c.operation()) ? POST_MESSAGE : c.operation();
    if (!OPERATIONS.contains(op)) {
      problems.add(Problem.error("operation", "Choose one of " + String.join(", ", OPERATIONS)));
      return problems;
    }
    if (Support.blank(c.channel())) {
      problems.add(Problem.error("channel", "Give the channel: an ID such as C0123ABCD, or a {{path}}."));
    }
    Support.checkTemplate("channel", c.channel(), problems);
    Support.checkTemplate("text", c.text(), problems);
    Support.checkTemplate("threadTs", c.threadTs(), problems);
    Support.checkTemplate("fileName", c.fileName(), problems);
    Support.checkTemplate("title", c.title(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    if (!Support.blank(c.text()) && !c.text().contains("{{") && c.text().length() > MAX_TEXT) {
      problems.add(
          Problem.error("text", "The text is over " + MAX_TEXT + " characters, which Slack takes at most."));
    }
    switch (op) {
      case POST_MESSAGE -> {
        if (Support.blank(c.text()) && Support.blank(c.blocks())) {
          problems.add(Problem.error("text", "Give the text to post, or blocks."));
        }
        if (!Support.blank(c.blocks())) {
          String f = c.blocks().strip();
          if (f.startsWith("[")) {
            try {
              JsonNode v = SlackApi.JSON.readTree(f);
              if (!v.isArray()) {
                problems.add(Problem.error("blocks", "The blocks must be a JSON array."));
              } else if (v.size() > MAX_BLOCKS) {
                problems.add(
                    Problem.error("blocks", "Slack takes at most " + MAX_BLOCKS + " blocks in one post."));
              }
            } catch (RuntimeException e) {
              problems.add(Problem.error("blocks", "Not valid JSON."));
            }
          } else if (!Path.isValid(f)) {
            problems.add(
                Problem.error("blocks", "Neither a JSON array (starting with [) nor a valid path."));
          }
        }
        if (Boolean.TRUE.equals(c.replyBroadcast()) && Support.blank(c.threadTs())) {
          problems.add(Problem.error("threadTs", "Also show in the channel needs a Thread to reply in."));
        }
      }
      case UPLOAD_FILE -> {
        if (Support.blank(c.attachment())) {
          problems.add(Problem.error("attachment", "Give the name of the attachment to upload."));
        }
      }
      default -> {}
    }
    return problems;
  }
}
