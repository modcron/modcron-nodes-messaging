// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.kit.Why;
import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.Multipart;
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
import com.modcron.node.Overloaded;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Telegram: one operation of a Telegram bot per Modcron message. Sends, edits, deletes and answers
 * are each made once: once a send may have reached Telegram it is never sent again (Telegram has
 * no way to tell a repeat), so a lost answer is an error that says it may or may not have been
 * sent. A 429 (Telegram did nothing) is waited out and tried again.
 */
@NodeType(
    id = "telegram",
    name = "Telegram",
    category = "messaging",
    icon = "brand-telegram",
    simulateSafe = true,
    description =
        "Does one thing as a Telegram bot for each Modcron message: send message (text, with"
            + " formatting, a reply and buttons), send photo or send document (from an attachment"
            + " or a URL), edit message, delete message, answer callback query (a button press),"
            + " get file (downloads a file into an attachment) or get chat. The chat defaults to"
            + " {{payload.chat.id}}, so Telegram In followed by Telegram answers in the same chat."
            + " Telegram's result is written to the result path. Anything Telegram refuses goes to"
            + " the error output in its words, such as 'Telegram answered 403: Forbidden: bot was"
            + " blocked by the user'. A send is never repeated once it may have reached Telegram:"
            + " if the answer is lost, the error says it may or may not have been carried out. A"
            + " 429 is waited out (up to 60 s) and tried again. Text over 4096 characters is"
            + " refused unless Split long text is on. When simulated nothing is sent: the result"
            + " shows the method, the chat and the text or file that would be sent; get file and"
            + " get chat read from Telegram once."
            + Help.NOT_TRIED)
public class Telegram implements ProcessNode<Telegram.Config> {

  /** Where the result goes when no result path is set. */
  static final String RESULT_PATH = "payload.telegram";

  /** Telegram's longest text of one Telegram message. */
  static final int MAX_TEXT = 4096;

  /** Telegram's longest caption of a photo or document. */
  static final int MAX_CAPTION = 1024;

  /** Telegram's longest text of an answer to a button press. */
  static final int MAX_ANSWER = 200;

  /** Telegram's largest callback data of a button, in bytes. */
  static final int MAX_CALLBACK_DATA = 64;

  /** Telegram's largest photo a bot uploads. */
  static final long MAX_PHOTO = 10L * 1000 * 1000;

  /** Telegram's largest file a bot uploads. */
  static final long MAX_UPLOAD = 50L * 1000 * 1000;

  /** Telegram lets a bot download files up to 20 MB. */
  static final int MAX_DOWNLOAD_MIB = 20;

  static final String SEND_MESSAGE = "send message";
  static final String SEND_PHOTO = "send photo";
  static final String SEND_DOCUMENT = "send document";
  static final String EDIT_MESSAGE = "edit message";
  static final String DELETE_MESSAGE = "delete message";
  static final String ANSWER_CALLBACK = "answer callback query";
  static final String GET_FILE = "get file";
  static final String GET_CHAT = "get chat";

  static final List<String> OPERATIONS =
      List.of(
          SEND_MESSAGE,
          SEND_PHOTO,
          SEND_DOCUMENT,
          EDIT_MESSAGE,
          DELETE_MESSAGE,
          ANSWER_CALLBACK,
          GET_FILE,
          GET_CHAT);

  static final Set<String> WITH_CHAT =
      Set.of(SEND_MESSAGE, SEND_PHOTO, SEND_DOCUMENT, EDIT_MESSAGE, DELETE_MESSAGE, GET_CHAT);

  public record Config(
      @Field(
              label = "Bot",
              kind = FieldKind.SERVICE,
              serviceType = "telegram-bot",
              required = true,
              help = Help.BOT)
          String bot,
      @Field(
              label = "Operation",
              kind = FieldKind.SELECT,
              required = true,
              options = {
                SEND_MESSAGE,
                SEND_PHOTO,
                SEND_DOCUMENT,
                EDIT_MESSAGE,
                DELETE_MESSAGE,
                ANSWER_CALLBACK,
                GET_FILE,
                GET_CHAT
              },
              defaultValue = "\"" + SEND_MESSAGE + "\"",
              help =
                  "What to do. send message: a text. send photo, send document: a file from an"
                      + " attachment or a URL, with the text as its caption. edit message: replace"
                      + " the text (and buttons) of a Telegram message the bot sent. delete"
                      + " message: delete a Telegram message. answer callback query: answer a"
                      + " button press (Telegram shows a spinner until it is answered). get file:"
                      + " download a file by its fileId into an attachment. get chat: Telegram's"
                      + " details of a chat.")
          String operation,
      @Field(
              label = "Chat",
              templates = true,
              defaultValue = "\"{{payload.chat.id}}\"",
              showWhen =
                  "operation="
                      + SEND_MESSAGE
                      + "|"
                      + SEND_PHOTO
                      + "|"
                      + SEND_DOCUMENT
                      + "|"
                      + EDIT_MESSAGE
                      + "|"
                      + DELETE_MESSAGE
                      + "|"
                      + GET_CHAT,
              help =
                  "The chat: its id (123456789, or -1001234567890 for a group or channel) or a"
                      + " channel's @username. The default, {{payload.chat.id}}, is the chat a"
                      + " Telegram In update came from, so the bot answers where it was spoken"
                      + " to. May use {{path}}.")
          String chat,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              templates = true,
              showWhen =
                  "operation="
                      + SEND_MESSAGE
                      + "|"
                      + SEND_PHOTO
                      + "|"
                      + SEND_DOCUMENT
                      + "|"
                      + EDIT_MESSAGE
                      + "|"
                      + ANSWER_CALLBACK,
              help =
                  "The text to send, up to 4096 characters; for a photo or document its caption,"
                      + " up to 1024; for answer callback query the notice Telegram shows the"
                      + " person who pressed the button, up to 200 (empty shows none). May use"
                      + " {{path}}.")
          String text,
      @Field(
              label = "Parse mode",
              kind = FieldKind.SELECT,
              options = {"none", "MarkdownV2", "HTML"},
              defaultValue = "\"none\"",
              showWhen =
                  "operation="
                      + SEND_MESSAGE
                      + "|"
                      + SEND_PHOTO
                      + "|"
                      + SEND_DOCUMENT
                      + "|"
                      + EDIT_MESSAGE,
              help =
                  "How Telegram reads formatting in the text. none: the text is shown as it is."
                      + " MarkdownV2 or HTML: Telegram's formatting (bold, links ...); a text that"
                      + " breaks its rules (an unescaped _ or <, say) is refused by Telegram, so"
                      + " text from outside is safest with none.")
          String parseMode,
      @Field(
              label = "Reply to",
              templates = true,
              showWhen =
                  "operation=" + SEND_MESSAGE + "|" + SEND_PHOTO + "|" + SEND_DOCUMENT,
              help =
                  "Optional. The id of a Telegram message in the same chat to answer, such as"
                      + " {{payload.messageId}}; Telegram shows the answer as a reply to it. If"
                      + " that Telegram message is gone, it is sent as an ordinary one. May use"
                      + " {{path}}.")
          String replyTo,
      @Field(
              label = "Buttons",
              kind = FieldKind.ROWS,
              showWhen =
                  "operation="
                      + SEND_MESSAGE
                      + "|"
                      + SEND_PHOTO
                      + "|"
                      + SEND_DOCUMENT
                      + "|"
                      + EDIT_MESSAGE,
              help =
                  "Optional. Buttons under the Telegram message (an inline keyboard). Each has a"
                      + " label and either callback data, which comes back to Telegram In as a"
                      + " callback_query update with payload.data, or a URL to open.")
          List<Button> buttons,
      @Field(
              label = "Buttons per row",
              kind = FieldKind.NUMBER,
              defaultValue = "1",
              showWhen =
                  "operation="
                      + SEND_MESSAGE
                      + "|"
                      + SEND_PHOTO
                      + "|"
                      + SEND_DOCUMENT
                      + "|"
                      + EDIT_MESSAGE,
              help = "How many buttons side by side, 1 to 8; the rest go on the rows below.")
          Integer buttonsPerRow,
      @Field(
              label = "Attachment",
              showWhen = "operation=" + SEND_PHOTO + "|" + SEND_DOCUMENT,
              help =
                  "The name of the Modcron message's attachment to send, uploaded to Telegram"
                      + " (a photo up to 10 MB, a document up to 50 MB). Give this or URL or file"
                      + " id, not both.")
          String attachment,
      @Field(
              label = "URL or file id",
              templates = true,
              showWhen = "operation=" + SEND_PHOTO + "|" + SEND_DOCUMENT,
              help =
                  "A URL Telegram fetches the file from itself (https://...), or the fileId of a"
                      + " file Telegram already has, such as {{payload.files[0].fileId}}. Give"
                      + " this or Attachment, not both. May use {{path}}.")
          String file,
      @Field(
              label = "Telegram message id",
              templates = true,
              defaultValue = "\"{{payload.messageId}}\"",
              showWhen = "operation=" + EDIT_MESSAGE + "|" + DELETE_MESSAGE,
              help =
                  "The id of the Telegram message to edit or delete, in the chat above. The"
                      + " default is the Telegram message a Telegram In update was about (for a"
                      + " button press, the Telegram message with the button). May use {{path}}.")
          String messageId,
      @Field(
              label = "Callback query id",
              templates = true,
              defaultValue = "\"{{payload.callbackQueryId}}\"",
              showWhen = "operation=" + ANSWER_CALLBACK,
              help =
                  "The button press to answer. The default is the one a Telegram In"
                      + " callback_query update carries. May use {{path}}.")
          String callbackQueryId,
      @Field(
              label = "Show as alert",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=" + ANSWER_CALLBACK,
              help =
                  "On: Telegram shows the text in a box the person must close. Off: a notice at"
                      + " the top of the chat that goes by itself.")
          Boolean showAlert,
      @Field(
              label = "File id",
              templates = true,
              defaultValue = "\"{{payload.files[0].fileId}}\"",
              showWhen = "operation=" + GET_FILE,
              help =
                  "The fileId of the file to download. The default is the first file of a"
                      + " Telegram In update. May use {{path}}.")
          String fileId,
      @Field(
              label = "Largest file (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "8",
              showWhen = "operation=" + GET_FILE,
              help =
                  "The largest file downloaded, in MB: 1 to 20 (Telegram lets a bot download up"
                      + " to 20 MB). A larger file is refused in words, before it is downloaded"
                      + " where Telegram says its size. The file is held in the server's working"
                      + " memory while the Modcron message goes on.")
          Integer downloadLimitMib,
      @Field(
              label = "Attachment name",
              templates = true,
              showWhen = "operation=" + GET_FILE,
              help =
                  "The name of the attachment the file becomes. Empty: the file's name in"
                      + " Telegram, such as photos/file_12.jpg becoming file_12.jpg. May use"
                      + " {{path}}.")
          String attachmentName,
      @Field(
              label = "Split long text",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=" + SEND_MESSAGE,
              help =
                  "Off: a text over 4096 characters is refused (error output). On: it is sent as"
                      + " several Telegram messages, cut at line breaks or spaces where it can;"
                      + " buttons go on the last. Only with parse mode none, whose text can be cut"
                      + " anywhere. If a later part fails, the error says how many were sent.")
          Boolean splitLongText,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where Telegram's result is written: the Telegram message sent or edited, true"
                      + " for a delete or an answer, the chat for get chat, the file's details for"
                      + " get file. Must be under payload. When simulated, what would be sent.")
          String resultPath) {}

  /** One button under a Telegram message. */
  public record Button(
      @Field(label = "Label", templates = true, help = "What the button says. May use {{path}}.")
          String label,
      @Field(
              label = "Callback data",
              templates = true,
              help =
                  "Sent back to the bot when the button is pressed (Telegram In's payload.data),"
                      + " up to 64 bytes. Give this or a URL. May use {{path}}.")
          String data,
      @Field(
              label = "URL",
              templates = true,
              help = "A link the button opens. Give this or callback data. May use {{path}}.")
          String url) {}

  private volatile BotApi.Client client;
  private volatile boolean alarmRaised;

  /**
   * Makes the bot's client and checks its token. A service that is missing or whose token is not
   * one does not stop the node: each Modcron message then goes to the error output saying so, and
   * the alarm is raised.
   */
  @Override
  public void start(NodeHost<Config> host) throws Exception {
    Config c = host.config();
    client = new BotApi.Client(c.bot(), null, limit(c));
    try {
      client.startWith(BotApi.of(host, c.bot(), null, limit(c)));
    } catch (NotSetUp e) {
      host.statusText(e.getMessage()); // waiting for a person, nothing is wrong: no alarm
      return;
    } catch (NodeError e) {
      host.alarm(e.getMessage());
      host.log().error(e.getMessage());
      return;
    }
    check(host);
  }

  /**
   * Checks the bot token with getMe, once, as the node starts (also when simulated: it changes
   * nothing), and writes the bot's @username to the node log. A refused token raises the alarm; a
   * Telegram that cannot be reached now is only logged: each operation says so itself.
   */
  private void check(NodeHost<Config> host) {
    try (BotApi once = BotApi.of(host, host.config().bot(), null, 0, 1)) {
      JsonNode me = once.read("getMe", Map.of(), null);
      host.log().info("Acting as the Telegram bot @" + me.path("username").asString(""));
    } catch (CallFailed f) {
      if (f.kind() == CallFailed.Kind.SIGN_IN_REFUSED) {
        String text =
            "Telegram refused the bot token of the service '"
                + host.config().bot()
                + "' ("
                + f.getMessage()
                + "): give the service the token @BotFather shows for the bot";
        host.alarm(text);
        alarmRaised = true;
        host.log().error(text);
      } else {
        host.log().warn("Could not check the bot token with Telegram now: " + f.getMessage());
      }
    } catch (NodeError e) {
      host.log().warn("Could not check the bot token with Telegram: " + Why.of(e));
    }
  }

  @Override
  public void stop(NodeHost<Config> host) {
    BotApi.Client k = client;
    if (k != null) {
      k.close();
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    // before the service is asked for or any field is read: whatever has changed since, those parts have been sent
    SentSoFar.refuseIfCut(host, in);
    boolean saidByTheMessage = false;
    try {
      Outputs out = withTheBot(in, host);
      saidByTheMessage = true;
      return out;
    } catch (NodeError | Overloaded e) {
      saidByTheMessage = true;
      SentSoFar.forget(host, in); // the message leaves by the error output, in words of its own
      throw e;
    } finally {
      if (!saidByTheMessage) {
        SentSoFar.log(host, in);
      }
    }
    // anything else thrown (the engine ending a wait, a crash it may retry) keeps what was sent
  }

  private Outputs withTheBot(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? SEND_MESSAGE : c.operation();
    // A bot token changed on the running service (a secret: no deploy, so no restart) is used
    // from this message on. The service gone, or its token not one, is said in words.
    try (BotApi.Use use = client.take(host)) {
      if (use.first()) {
        host.clearAlarm(); // the service has a usable token now
        host.statusText(null);
      }
      return handle(in, host, use.api(), op);
    }
  }

  private Outputs handle(Message in, NodeHost<Config> host, BotApi a, String op)
      throws NodeError {
    Message out =
        switch (op) {
          case SEND_MESSAGE -> sendMessage(in, host, a);
          case SEND_PHOTO -> sendFile(in, host, a, "sendPhoto", "photo", MAX_PHOTO);
          case SEND_DOCUMENT -> sendFile(in, host, a, "sendDocument", "document", MAX_UPLOAD);
          case EDIT_MESSAGE -> editMessage(in, host, a);
          case DELETE_MESSAGE -> deleteMessage(in, host, a);
          case ANSWER_CALLBACK -> answerCallback(in, host, a);
          case GET_FILE -> getFile(in, host, a);
          case GET_CHAT -> getChat(in, host, a);
          default -> throw new NodeError("Unknown operation '" + op + "'");
        };
    if (alarmRaised) {
      alarmRaised = false;
      host.clearAlarm(); // Telegram took the token after all
    }
    return Outputs.to("out", out);
  }

  // ---------------------------------------------------------------- operations

  private Message sendMessage(Message in, NodeHost<Config> host, BotApi a) throws NodeError {
    Config c = host.config();
    JsonNode chat = chat(c, in);
    String text = Support.render(c.text(), in);
    if (text.isBlank()) {
      throw new NodeError("There is no text to send");
    }
    String mode = parseMode(c);
    List<String> parts = List.of(text);
    if (text.length() > MAX_TEXT) {
      if (!Boolean.TRUE.equals(c.splitLongText())) {
        throw new NodeError(
            "The text is "
                + text.length()
                + " characters; Telegram takes at most "
                + MAX_TEXT
                + " in one Telegram message. Shorten it, or turn on Split long text");
      }
      if (mode != null) {
        throw new NodeError(
            "The text is "
                + text.length()
                + " characters, over Telegram's "
                + MAX_TEXT
                + ", and Split long text cuts only text with parse mode none (cutting "
                + mode
                + " could break its formatting)");
      }
      parts = split(text, MAX_TEXT);
    }
    JsonNode keyboard = keyboard(c, in);
    Long replyTo = optionalNumber(c.replyTo(), in, "Telegram message id to reply to");
    List<ObjectNode> bodies = new ArrayList<>();
    for (int i = 0; i < parts.size(); i++) {
      ObjectNode b = Support.F.objectNode();
      b.set("chat_id", chat);
      b.put("text", parts.get(i));
      if (mode != null) {
        b.put("parse_mode", mode);
      }
      if (replyTo != null && i == 0) {
        b.set("reply_parameters", replyParameters(replyTo));
      }
      if (keyboard != null && i == parts.size() - 1) {
        b.set("reply_markup", keyboard);
      }
      bodies.add(b);
    }
    if (a.simulating()) {
      ObjectNode p = preview("sendMessage", chat);
      p.put("text", text);
      p.put("parts", parts.size());
      if (keyboard != null) {
        p.set("buttons", keyboard);
      }
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    if (bodies.size() == 1) {
      return Support.write(in, c.resultPath(), a.write("sendMessage", bodies.getFirst()));
    }
    ArrayNode results = Support.F.arrayNode();
    int end = 0; // of the parts sent, in the whole text
    for (int i = 0; i < bodies.size(); i++) {
      int start = text.indexOf(parts.get(i), end); // past the space or line break the cut let go
      if (i > 0) {
        SentSoFar.keep(host, in, i, bodies.size(), start);
      }
      end = start + parts.get(i).length();
      try {
        results.add(a.write("sendMessage", bodies.get(i)));
      } catch (NodeError e) {
        throw new NodeError(
            (i == 0 ? "None" : i + " of " + bodies.size())
                + " parts of the text were sent; part "
                + (i + 1)
                + " failed: "
                + Why.of(e),
            e);
      }
    }
    SentSoFar.forget(host, in);
    return Support.write(in, c.resultPath(), results);
  }

  private Message sendFile(
      Message in, NodeHost<Config> host, BotApi a, String method, String field, long max)
      throws NodeError {
    Config c = host.config();
    JsonNode chat = chat(c, in);
    String caption = Support.render(c.text(), in);
    if (caption.length() > MAX_CAPTION) {
      throw new NodeError(
          "The caption is "
              + caption.length()
              + " characters; Telegram takes at most "
              + MAX_CAPTION
              + " under a photo or document");
    }
    String mode = parseMode(c);
    JsonNode keyboard = keyboard(c, in);
    Long replyTo = optionalNumber(c.replyTo(), in, "Telegram message id to reply to");
    String name = Support.blank(c.attachment()) ? "" : c.attachment().strip();
    String file = Support.text(c.file(), in);
    if (name.isEmpty() == file.isEmpty()) {
      throw new NodeError(
          name.isEmpty()
              ? "There is no file to send: give an attachment, or a URL or file id"
              : "Give an attachment or a URL or file id, not both");
    }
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
      if (att.size() > max) {
        throw new NodeError(
            "The attachment '"
                + name
                + "' is "
                + Support.mib(att.size())
                + "; Telegram takes at most "
                + (max / 1_000_000)
                + " MB for a "
                + field
                + " from a bot");
      }
    }
    if (a.simulating()) {
      ObjectNode p = preview(method, chat);
      if (att != null) {
        p.put("attachment", name);
        p.put("size", att.size());
      } else {
        p.put(field, file);
      }
      p.put("caption", caption);
      if (keyboard != null) {
        p.set("buttons", keyboard);
      }
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    if (att == null) {
      ObjectNode b = Support.F.objectNode();
      b.set("chat_id", chat);
      b.put(field, file);
      common(b, caption, mode, replyTo, keyboard);
      return Support.write(in, c.resultPath(), a.write(method, b));
    }
    // Streamed from the attachment as it is sent: no second copy of the file.
    Multipart form =
        Multipart.form()
            .field("chat_id", chat.asString())
            .field("caption", caption.isEmpty() ? null : caption)
            .field("parse_mode", mode)
            .field("reply_parameters", replyTo == null ? null : replyParameters(replyTo).toString())
            .field("reply_markup", keyboard == null ? null : keyboard.toString())
            .file(field, name, att);
    return Support.write(in, c.resultPath(), a.write(method, form));
  }

  private Message editMessage(Message in, NodeHost<Config> host, BotApi a) throws NodeError {
    Config c = host.config();
    JsonNode chat = chat(c, in);
    long id = Support.number(c.messageId(), in, "Telegram message id");
    String text = Support.render(c.text(), in);
    if (text.isBlank()) {
      throw new NodeError("There is no text to edit the Telegram message to");
    }
    String mode = parseMode(c);
    if (mode == null && text.length() > MAX_TEXT) {
      throw new NodeError(
          "The text is "
              + text.length()
              + " characters; Telegram takes at most "
              + MAX_TEXT
              + " in one Telegram message");
    }
    JsonNode keyboard = keyboard(c, in);
    ObjectNode b = Support.F.objectNode();
    b.set("chat_id", chat);
    b.put("message_id", id);
    b.put("text", text);
    if (mode != null) {
      b.put("parse_mode", mode);
    }
    if (keyboard != null) {
      b.set("reply_markup", keyboard);
    }
    if (a.simulating()) {
      ObjectNode p = preview("editMessageText", chat);
      p.put("messageId", id);
      p.put("text", text);
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    return Support.write(in, c.resultPath(), a.write("editMessageText", b));
  }

  private Message deleteMessage(Message in, NodeHost<Config> host, BotApi a) throws NodeError {
    Config c = host.config();
    JsonNode chat = chat(c, in);
    long id = Support.number(c.messageId(), in, "Telegram message id");
    if (a.simulating()) {
      ObjectNode p = preview("deleteMessage", chat);
      p.put("messageId", id);
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    ObjectNode b = Support.F.objectNode();
    b.set("chat_id", chat);
    b.put("message_id", id);
    return Support.write(in, c.resultPath(), a.write("deleteMessage", b));
  }

  private Message answerCallback(Message in, NodeHost<Config> host, BotApi a) throws NodeError {
    Config c = host.config();
    String id = Support.required(c.callbackQueryId(), in, "callback query id");
    String text = Support.render(c.text(), in).strip();
    if (text.length() > MAX_ANSWER) {
      throw new NodeError(
          "The text is "
              + text.length()
              + " characters; Telegram shows at most "
              + MAX_ANSWER
              + " when it answers a button press");
    }
    ObjectNode b = Support.F.objectNode();
    b.put("callback_query_id", id);
    if (!text.isEmpty()) {
      b.put("text", text);
    }
    if (Boolean.TRUE.equals(c.showAlert())) {
      b.put("show_alert", true);
    }
    if (a.simulating()) {
      ObjectNode p = Support.F.objectNode();
      p.put("simulated", true);
      p.put("method", "answerCallbackQuery");
      p.put("callbackQueryId", id);
      p.put("text", text);
      host.log().info(simulated(p));
      return Support.write(in, c.resultPath(), p);
    }
    return Support.write(in, c.resultPath(), a.write("answerCallbackQuery", b));
  }

  private Message getFile(Message in, NodeHost<Config> host, BotApi a) throws NodeError {
    Config c = host.config();
    String fileId = Support.required(c.fileId(), in, "file id");
    long limit = limit(c);
    JsonNode info = a.read("getFile", Map.of("file_id", fileId), null);
    String path = info.path("file_path").asString("");
    long size = info.path("file_size").asLong(-1);
    if (size > limit) {
      throw new NodeError(
          "The file is "
              + Support.mib(size)
              + ", larger than the "
              + Support.mib(limit)
              + " this node downloads (Largest file)");
    }
    if (path.isEmpty()) {
      throw new NodeError("Telegram gave no path to download the file from");
    }
    String name = Support.text(c.attachmentName(), in);
    if (name.isEmpty()) {
      name = Updates.safeName(path.substring(path.lastIndexOf('/') + 1));
    }
    ObjectNode r = Support.F.objectNode();
    r.put("fileId", info.path("file_id").asString(fileId));
    r.put("fileUniqueId", info.path("file_unique_id").asString(""));
    if (size >= 0) {
      r.put("size", size);
    }
    r.put("attachment", name);
    if (a.simulating()) {
      r.put("simulated", true);
      host.log().info("Simulated: would download the file into the attachment '" + name + "'");
      return Support.write(in, c.resultPath(), r);
    }
    KitAnswer body;
    try {
      body = a.download(path);
    } catch (CallFailed f) {
      if (f.kind() == CallFailed.Kind.TOO_LARGE) {
        throw new NodeError(
            "The file is larger than the "
                + Support.mib(limit)
                + " this node downloads (Largest file)");
      }
      throw f;
    }
    try (body) {
      r.put("size", body.size());
      Message out = Support.write(in, c.resultPath(), r);
      return body.attachTo(out, name);
    }
  }

  private Message getChat(Message in, NodeHost<Config> host, BotApi a) throws NodeError {
    Config c = host.config();
    JsonNode chat = chat(c, in);
    JsonNode result = a.read("getChat", Map.of("chat_id", chat.asString()), null);
    return Support.write(in, c.resultPath(), result);
  }

  // ---------------------------------------------------------------- parts

  /** The chat: a number as a number, a @username as text. */
  static JsonNode chat(Config c, Message in) throws NodeError {
    String t = Support.required(c.chat(), in, "chat");
    if (t.matches("-?[0-9]{1,20}")) {
      try {
        return Support.F.numberNode(Long.parseLong(t));
      } catch (NumberFormatException e) {
        // too large for a chat id: refused below
      }
    }
    if (t.matches("@[A-Za-z][A-Za-z0-9_]{2,63}")) {
      return Support.F.stringNode(t);
    }
    throw new NodeError(
        "The chat must be a chat id (a whole number) or a channel's @username, not '"
            + Support.cut(t, 40)
            + "'");
  }

  /** Telegram's parse_mode, or null for none. */
  static String parseMode(Config c) {
    String m = c.parseMode();
    return m == null || m.isBlank() || m.equals("none") ? null : m;
  }

  private static Long optionalNumber(String template, Message in, String what) throws NodeError {
    if (Support.text(template, in).isEmpty()) {
      return null;
    }
    return Support.number(template, in, what);
  }

  private static ObjectNode replyParameters(long messageId) {
    ObjectNode r = Support.F.objectNode();
    r.put("message_id", messageId);
    r.put("allow_sending_without_reply", true);
    return r;
  }

  private static void common(
      ObjectNode b, String caption, String mode, Long replyTo, JsonNode keyboard) {
    if (!caption.isEmpty()) {
      b.put("caption", caption);
    }
    if (mode != null) {
      b.put("parse_mode", mode);
    }
    if (replyTo != null) {
      b.set("reply_parameters", replyParameters(replyTo));
    }
    if (keyboard != null) {
      b.set("reply_markup", keyboard);
    }
  }

  /** The inline keyboard from the buttons, or null when there are none. */
  static JsonNode keyboard(Config c, Message in) throws NodeError {
    if (c.buttons() == null || c.buttons().isEmpty()) {
      return null;
    }
    int perRow = c.buttonsPerRow() == null ? 1 : Math.max(1, Math.min(8, c.buttonsPerRow()));
    ArrayNode rows = Support.F.arrayNode();
    ArrayNode row = null;
    int n = 0;
    for (Button b : c.buttons()) {
      n++;
      String label = Support.text(b.label(), in);
      String data = Support.text(b.data(), in);
      String url = Support.text(b.url(), in);
      if (label.isEmpty()) {
        throw new NodeError("Button " + n + " has no label");
      }
      if (data.isEmpty() == url.isEmpty()) {
        throw new NodeError(
            "Button " + n + " needs " + (data.isEmpty() ? "callback data or a URL" : "callback"
                + " data or a URL, not both"));
      }
      if (data.getBytes(StandardCharsets.UTF_8).length > MAX_CALLBACK_DATA) {
        throw new NodeError(
            "The callback data of button "
                + n
                + " is "
                + data.getBytes(StandardCharsets.UTF_8).length
                + " bytes; Telegram takes at most "
                + MAX_CALLBACK_DATA);
      }
      ObjectNode button = Support.F.objectNode();
      button.put("text", label);
      if (!data.isEmpty()) {
        button.put("callback_data", data);
      } else {
        button.put("url", url);
      }
      if (row == null || row.size() >= perRow) {
        row = rows.addArray();
      }
      row.add(button);
    }
    ObjectNode k = Support.F.objectNode();
    k.set("inline_keyboard", rows);
    return k;
  }

  /**
   * A text cut into parts of at most {@code max} characters, at the last line break in each part
   * where there is one, else at the last space, else anywhere (never inside a character).
   */
  static List<String> split(String text, int max) {
    List<String> parts = new ArrayList<>();
    int at = 0;
    while (text.length() - at > max) {
      int end = at + max;
      int cut = text.lastIndexOf('\n', end - 1);
      if (cut <= at) {
        cut = text.lastIndexOf(' ', end - 1);
      }
      if (cut <= at) {
        cut = end;
        if (Character.isHighSurrogate(text.charAt(cut - 1))) {
          cut--;
        }
        parts.add(text.substring(at, cut));
        at = cut;
      } else {
        parts.add(text.substring(at, cut));
        at = cut + 1; // the line break or space goes
      }
    }
    if (at < text.length()) {
      parts.add(text.substring(at));
    }
    return parts;
  }

  /** The largest file downloaded, in bytes. */
  static long limit(Config c) {
    int mib = c.downloadLimitMib() == null ? 8 : c.downloadLimitMib();
    mib = Math.max(1, Math.min(MAX_DOWNLOAD_MIB, mib));
    return (long) mib * 1024 * 1024;
  }

  private static ObjectNode preview(String method, JsonNode chat) {
    ObjectNode p = Support.F.objectNode();
    p.put("simulated", true);
    p.put("method", method);
    p.set("chat", chat);
    return p;
  }

  private static String simulated(ObjectNode p) {
    return "Simulated: would call "
        + p.path("method").asString()
        + (p.has("chat") ? " for chat " + p.path("chat").asString() : "")
        + "; nothing was sent";
  }

  // ---------------------------------------------------------------- validation

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    String op = Support.blank(c.operation()) ? SEND_MESSAGE : c.operation();
    if (!OPERATIONS.contains(op)) {
      problems.add(Problem.error("operation", "Choose one of " + String.join(", ", OPERATIONS)));
      return problems;
    }
    if (WITH_CHAT.contains(op) && Support.blank(c.chat())) {
      problems.add(Problem.error("chat", "Give the chat: an id, a @channel or a {{path}}."));
    }
    Support.checkTemplate("chat", c.chat(), problems);
    Support.checkTemplate("text", c.text(), problems);
    Support.checkTemplate("replyTo", c.replyTo(), problems);
    Support.checkTemplate("file", c.file(), problems);
    Support.checkTemplate("messageId", c.messageId(), problems);
    Support.checkTemplate("callbackQueryId", c.callbackQueryId(), problems);
    Support.checkTemplate("fileId", c.fileId(), problems);
    Support.checkTemplate("attachmentName", c.attachmentName(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    switch (op) {
      case SEND_MESSAGE -> {
        if (Support.blank(c.text())) {
          problems.add(Problem.error("text", "Give the text to send."));
        } else if (!c.text().contains("{{") && c.text().length() > MAX_TEXT) {
          if (!Boolean.TRUE.equals(c.splitLongText())) {
            problems.add(
                Problem.error(
                    "text",
                    "The text is "
                        + c.text().length()
                        + " characters; Telegram takes at most "
                        + MAX_TEXT
                        + ". Shorten it, or turn on Split long text."));
          }
        }
        if (Boolean.TRUE.equals(c.splitLongText()) && parseMode(c) != null) {
          problems.add(
              Problem.error(
                  "splitLongText",
                  "Split long text cuts only text with parse mode none: cutting "
                      + parseMode(c)
                      + " could break its formatting."));
        }
      }
      case SEND_PHOTO, SEND_DOCUMENT -> {
        boolean att = !Support.blank(c.attachment());
        boolean file = !Support.blank(c.file());
        if (att == file) {
          problems.add(
              Problem.error(
                  att ? "file" : "attachment",
                  att
                      ? "Give an attachment or a URL or file id, not both."
                      : "Give an attachment, or a URL or file id."));
        }
        if (!Support.blank(c.text())
            && !c.text().contains("{{")
            && c.text().length() > MAX_CAPTION) {
          problems.add(
              Problem.error(
                  "text",
                  "A caption takes at most " + MAX_CAPTION + " characters in Telegram."));
        }
      }
      case EDIT_MESSAGE -> {
        if (Support.blank(c.text())) {
          problems.add(Problem.error("text", "Give the new text."));
        }
        if (Support.blank(c.messageId())) {
          problems.add(Problem.error("messageId", "Give the Telegram message id."));
        }
      }
      case DELETE_MESSAGE -> {
        if (Support.blank(c.messageId())) {
          problems.add(Problem.error("messageId", "Give the Telegram message id."));
        }
      }
      case ANSWER_CALLBACK -> {
        if (Support.blank(c.callbackQueryId())) {
          problems.add(Problem.error("callbackQueryId", "Give the callback query id."));
        }
      }
      case GET_FILE -> {
        if (Support.blank(c.fileId())) {
          problems.add(Problem.error("fileId", "Give the file id."));
        }
        Integer mib = c.downloadLimitMib();
        if (mib != null && (mib < 1 || mib > MAX_DOWNLOAD_MIB)) {
          problems.add(
              Problem.error(
                  "downloadLimitMib",
                  "From 1 to "
                      + MAX_DOWNLOAD_MIB
                      + " MB: Telegram lets a bot download up to 20 MB."));
        }
      }
      default -> {}
    }
    if (c.buttons() != null) {
      int n = 0;
      for (Button b : c.buttons()) {
        n++;
        if (b == null || Support.blank(b.label())) {
          problems.add(Problem.error("buttons", "Button " + n + " has no label."));
          continue;
        }
        if (Support.blank(b.data()) == Support.blank(b.url())) {
          problems.add(
              Problem.error(
                  "buttons",
                  "Button "
                      + n
                      + " needs "
                      + (Support.blank(b.data())
                          ? "callback data or a URL."
                          : "callback data or a URL, not both.")));
        }
      }
    }
    Integer per = c.buttonsPerRow();
    if (per != null && (per < 1 || per > 8)) {
      problems.add(Problem.error("buttonsPerRow", "From 1 to 8."));
    }
    return problems;
  }
}
