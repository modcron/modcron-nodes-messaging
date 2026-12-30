// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.kit.Why;
import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.Page;
import com.modcron.kit.PollingTrigger;
import com.modcron.node.Attachment;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeType;
import com.modcron.node.Problem;
import com.modcron.node.TriggerHost;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Telegram In: what people send a Telegram bot, one Modcron message per update, by long polling
 * (getUpdates), so the server needs no address the internet can reach. The saved place is the next
 * update id: it is saved only after the update's message was sent, and Telegram is told an update
 * was taken (by asking from after it) only then, so a restart or an upgrade loses and repeats
 * nothing.
 */
@NodeType(
    id = "telegram-in",
    name = "Telegram In",
    category = "messaging",
    icon = "brand-telegram",
    takesOutsideInput = true,
    description =
        "Receives what people send a Telegram bot: one Modcron message per update (a Telegram"
            + " message, an edited one, a channel post or a button press), with the chat, the"
            + " sender, the text and file references (fileId, size, name) in the same shape for"
            + " each. It asks Telegram for updates by long polling, so the server needs no address"
            + " the internet can reach; webhook mode, for a server that can be reached from"
            + " outside, comes later. Anyone can message a bot: name the chats it may hear in"
            + " Allowed chats before a flow acts on commands. Updates are taken in order; Telegram"
            + " is told an update was taken only after its Modcron message was sent, so a restart"
            + " or an upgrade loses and repeats nothing. On its first start it also sends what"
            + " people sent the bot before that Telegram still keeps (up to the last 24 hours)"
            + " and nobody has read yet. Only one Telegram In (or other program)"
            + " may read a bot's updates at a time: a second one makes Telegram answer 409, which"
            + " the node log says in words. A trigger has no error output: trouble reaching"
            + " Telegram, or a setting that needs a change, raises the node's alarm, and the"
            + " trigger keeps trying and goes on by itself once the cause is gone. It waits"
            + " longer after each failure: at most 1 minute when Telegram cannot be reached, 5"
            + " minutes when a change is needed, 15 minutes when Telegram answers that it cannot"
            + " serve now. Only a refused bot token (401) can end the"
            + " polling: the trigger tries 5 times, spread over a little more than 8 minutes, then"
            + " ends its polling and its alarm stays. Correct the bot token under Settings › Services and it"
            + " goes on by itself, with no reset; if the token was right all along, reset the node."
            + " Triggered by hand, it looks at once, without waiting at"
            + " Telegram; if it was waiting there, that wait ends (nothing is lost or sent twice),"
            + " and if updates were coming in, it lets them be sent first."
            + Help.NOT_TRIED)
public class TelegramIn extends PollingTrigger<TelegramIn.Config> {

  /**
   * The step of the retries in trouble. While all is well a poll follows the last at once (long
   * polling: Telegram holds each one up to 50 s until something is new).
   */
  static final Duration RETRY_STEP = Duration.ofSeconds(10);

  /** The most updates Telegram gives in one getUpdates. */
  static final int PAGE = 100;

  /** Telegram lets a bot download files up to 20 MB. */
  static final int MAX_DOWNLOAD_MIB = 20;

  /** Dropped updates logged one by one before only every hundredth is. */
  static final int DROPS_LOGGED = 10;

  public record Config(
      @Field(
              label = "Bot",
              kind = FieldKind.SERVICE,
              serviceType = "telegram-bot",
              required = true,
              help = Help.BOT)
          String bot,
      @Field(
              label = "Updates",
              kind = FieldKind.MULTISELECT,
              options = {"message", "edited_message", "channel_post", "callback_query"},
              defaultValue = "[\"message\",\"callback_query\"]",
              required = true,
              help =
                  "What to receive. message: a Telegram message sent to the bot or in a group it"
                      + " is in. edited_message: a Telegram message edited later. channel_post: a"
                      + " post in a channel the bot is an admin of. callback_query: a press of a"
                      + " button the bot sent (answer it with the Telegram node's answer"
                      + " callback query).")
          List<String> updates,
      @Field(
              label = "Allowed chats",
              kind = FieldKind.LIST,
              help =
                  "Optional. The chats to hear: chat ids (such as 123456789 or -1001234567890) or"
                      + " usernames (@channel). Updates from any other chat are dropped and"
                      + " counted in the node log. Empty hears every chat. Anyone can find and"
                      + " message a bot, so name the chats here for any flow that acts on what it"
                      + " is sent.")
          List<String> allowedChats,
      @Field(
              label = "Download files",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              help =
                  "Off: photos, documents and other files are file references only (fileId,"
                      + " size, name), downloaded later with the Telegram node's get file if"
                      + " needed. On: each file up to the size below is downloaded and put on the"
                      + " Modcron message as an attachment (files[n].attachment names it); a"
                      + " larger one stays a reference (files[n].notDownloaded says why).")
          Boolean downloadFiles,
      @Field(
              label = "Largest file (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "8",
              showWhen = "downloadFiles=true",
              help =
                  "The largest file downloaded, in MB: 1 to 20 (Telegram lets a bot download up"
                      + " to 20 MB). It is held in the server's working memory while the Modcron"
                      + " message is sent.")
          Integer downloadLimitMib) {}

  private volatile BotApi.Client client;

  /** The other bot the node log was last told of, so it is said once. */
  private volatile String toldOtherBot;
  private volatile boolean checked;
  private final AtomicLong dropped = new AtomicLong();

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Integer mib = c.downloadLimitMib();
    if (Boolean.TRUE.equals(c.downloadFiles())
        && mib != null
        && (mib < 1 || mib > MAX_DOWNLOAD_MIB)) {
      problems.add(
          Problem.error(
              "downloadLimitMib",
              "From 1 to " + MAX_DOWNLOAD_MIB + " MB: Telegram lets a bot download up to 20 MB."));
    }
    if (c.allowedChats() != null) {
      for (String chat : c.allowedChats()) {
        if (chat != null && !chat.isBlank() && AllowedChats.entry(chat) == null) {
          problems.add(
              Problem.error(
                  "allowedChats",
                  "'"
                      + Support.cut(chat.strip(), 40)
                      + "' is neither a chat id (a whole number) nor a username (@name)."));
        }
      }
    }
    return problems;
  }

  @Override
  protected Duration interval(Config c) {
    return RETRY_STEP;
  }

  /** getUpdates waits at Telegram until something is new: the kit's long-poll mode. */
  @Override
  protected boolean longPolls(Config c) {
    return true;
  }

  @Override
  protected String serviceName(Config c) {
    return BotApi.SERVICE;
  }

  /** The service as it is now, which is what the next poll signs in with. */
  @Override
  protected Record signsInWith(TriggerHost<Config> host) throws Exception {
    return BotApi.settings(host, host.config().bot());
  }

  @Override
  protected String credentialName(Config c) {
    return "bot token";
  }

  @Override
  protected void started(TriggerHost<Config> host) throws Exception {
    client = new BotApi.Client(host.config().bot(), waits(), limit(host.config()));
    try {
      client.startWith(BotApi.of(host, host.config().bot(), waits(), limit(host.config())));
    } catch (NotSetUp | MustChange waiting) {
      // neither may fail the start: the first poll says it, in the status or the alarm, and waits
    }
  }

  @Override
  protected void stopping(TriggerHost<Config> host) {
    BotApi.Client k = client;
    if (k != null) {
      k.close();
    }
  }

  @Override
  protected String describe(JsonNode place) {
    return place == null ? "the first run" : "update " + offset(place);
  }

  /**
   * The place: the next update id with the number of the bot it belongs to, {@code {"bot":
   * "123456789", "next": 1003}}, saved together so neither is ever without the other. 0.1.0 saved
   * the update id alone (a number): that place is taken as the bot's the service has now.
   */
  static JsonNode place(String bot, long next) {
    ObjectNode p = Support.F.objectNode();
    p.put("bot", bot);
    p.put("next", next);
    return p;
  }

  /** The next update id a place says. */
  static long offset(JsonNode place) {
    return place.isObject() ? place.path("next").asLong() : place.asLong();
  }

  /** The bot a place belongs to, or null for a place 0.1.0 saved (whichever bot it has now). */
  static String botOf(JsonNode place) {
    return place.isObject() ? place.path("bot").asString("") : null;
  }

  @Override
  protected Trouble trouble(Throwable e) {
    return e instanceof MustChange ? Trouble.OPERATOR_MUST_CHANGE : super.trouble(e);
  }

  @Override
  protected Page poll(Poll<Config> poll) throws Exception {
    TriggerHost<Config> host = poll.host();
    try (BotApi.Use use = client.take(host)) {
      if (use.changed()) {
        checked = false; // the service's token or server changed: asked again who the bot is
      }
      return poll(poll, use.api());
    }
  }

  private Page poll(Poll<Config> poll, BotApi a) throws Exception {
    TriggerHost<Config> host = poll.host();
    Config c = poll.config();
    if (!checked) {
      JsonNode me = a.read("getMe", Map.of(), null);
      host.log().info("Reading the updates of the Telegram bot @" + me.path("username").asString(""));
      checked = true;
    }
    Map<String, String> q = new LinkedHashMap<>();
    String bot = a.botNumber();
    long offset = -1;
    if (!poll.firstRun()) {
      // Update ids are a bot's own: the next update id of another bot (the service given another
      // bot's token) would make Telegram drop this bot's updates below it as confirmed. So a place
      // of another bot is not used: its updates are read as on a first run.
      String placeBot = botOf(poll.place());
      if (placeBot == null || placeBot.equals(bot)) {
        offset = offset(poll.place());
      } else if (!bot.equals(toldOtherBot)) {
        toldOtherBot = bot;
        host.log().info(
            "The service now has the token of another bot (number "
                + bot
                + "): its updates are read as on a first run, not from the place of the bot before");
      }
    }
    if (offset >= 0) {
      q.put("offset", Long.toString(offset));
    }
    int wait = poll.byHand() ? 0 : BotApi.LONG_POLL_SECONDS;
    q.put("timeout", Integer.toString(wait));
    q.put("limit", Integer.toString(PAGE));
    List<String> kinds = kinds(c);
    ArrayNode allowed = Support.F.arrayNode();
    kinds.forEach(allowed::add);
    q.put("allowed_updates", allowed.toString());
    JsonNode result = a.read("getUpdates", q, Duration.ofSeconds(wait + 20));
    if (!result.isEmpty()) {
      poll.answered(); // from here a trigger by hand waits for these, rather than ending the poll
    }
    AllowedChats chats = AllowedChats.of(c.allowedChats());
    Set<String> wanted = new HashSet<>(kinds);
    List<Page.Item> items = new ArrayList<>();
    long next = offset;
    for (JsonNode u : result) {
      long id = u.path("update_id").asLong();
      next = Math.max(next, id + 1);
      String kind = Updates.kind(u);
      if (kind == null || !wanted.contains(kind)) {
        continue; // asked for by an earlier config, or a kind this node does not know
      }
      JsonNode chat = Updates.chat(u, kind);
      if (!chats.allows(chat)) {
        drop(host, chat);
        continue;
      }
      ObjectNode payload = Updates.payload(u, kind);
      Page.Item item = Page.Item.of(Long.toString(id), payload);
      if (Boolean.TRUE.equals(c.downloadFiles()) && !payload.path("files").isEmpty()) {
        List<Attachment> files = download(a, host, payload, limit(c));
        for (Attachment f : files) {
          item = item.with(f);
        }
        if (!files.isEmpty()) {
          // One update's files at a time in working memory: the page ends after it, and the next
          // poll follows at once.
          items.add(item);
          return Page.last(items, place(bot, id + 1));
        }
      }
      items.add(item);
    }
    return Page.last(items, next >= 0 ? place(bot, next) : null);
  }

  /** The kinds asked for: the default when none is chosen. */
  static List<String> kinds(Config c) {
    List<String> k = new ArrayList<>();
    if (c.updates() != null) {
      for (String s : c.updates()) {
        if (s != null && Updates.KINDS.contains(s) && !k.contains(s)) {
          k.add(s);
        }
      }
    }
    return k.isEmpty() ? List.of("message", "callback_query") : k;
  }

  /** The largest file downloaded, in bytes. */
  static long limit(Config c) {
    int mib = c.downloadLimitMib() == null ? 8 : c.downloadLimitMib();
    mib = Math.max(1, Math.min(MAX_DOWNLOAD_MIB, mib));
    return (long) mib * 1024 * 1024;
  }

  private void drop(TriggerHost<Config> host, JsonNode chat) {
    long n = dropped.incrementAndGet();
    if (n <= DROPS_LOGGED || n % 100 == 0) {
      String from =
          chat.isObject()
              ? "chat " + chat.path("id").asLong() + " (" + chat.path("type").asString("") + ")"
              : "a chat Telegram did not name";
      host.log()
          .info(
              "Dropped an update from "
                  + from
                  + ": it is not in Allowed chats ("
                  + Support.count(n, "update")
                  + " dropped since the trigger started"
                  + (n == DROPS_LOGGED ? "; from now on every hundredth is logged" : "")
                  + ")");
    }
  }

  /**
   * Downloads the files of one update up to the limit, as attachments; a file over it, or one
   * Telegram will not give, stays a reference and says why. An outage or a busy server is thrown:
   * the poll is tried again from the same place.
   */
  private List<Attachment> download(
      BotApi a, TriggerHost<Config> host, ObjectNode payload, long limit) throws Exception {
    List<Attachment> out = new ArrayList<>();
    Set<String> names = new HashSet<>();
    for (JsonNode f : payload.path("files")) {
      ObjectNode file = (ObjectNode) f;
      long size = file.path("size").asLong(-1);
      if (size > limit) {
        file.put(
            "notDownloaded",
            "It is " + Support.mib(size) + ", larger than the " + Support.mib(limit) + " limit");
        continue;
      }
      try {
        JsonNode info =
            a.read("getFile", Map.of("file_id", file.path("fileId").asString()), null);
        String path = info.path("file_path").asString("");
        if (path.isEmpty()) {
          file.put("notDownloaded", "Telegram gave no file path for it");
          continue;
        }
        try (KitAnswer body = a.download(path)) {
          String name = unique(file.path("name").asString("file"), names);
          out.add(body.attachment(name));
          file.put("attachment", name);
          if (!file.has("size")) {
            file.put("size", out.getLast().size());
          }
        }
      } catch (CallFailed e) {
        CallFailed.Kind kind = e.kind();
        if (kind == CallFailed.Kind.TOO_LARGE) {
          file.put("notDownloaded", "It is larger than the " + Support.mib(limit) + " limit");
        } else if (kind == CallFailed.Kind.REFUSED || kind == CallFailed.Kind.NOT_ON_SERVICE) {
          file.put("notDownloaded", e.getMessage());
          host.log().warn("A file of update " + payload.path("updateId") + " was not downloaded: "
              + Why.of(e));
        } else {
          throw e;
        }
      }
    }
    return out;
  }

  private static String unique(String name, Set<String> taken) {
    String n = name;
    for (int i = 2; !taken.add(n); i++) {
      n = i + "-" + name;
    }
    return n;
  }

  /** The chats a trigger hears: ids and usernames; empty hears all. */
  record AllowedChats(Set<Long> ids, Set<String> usernames) {
    static AllowedChats of(List<String> entries) {
      Set<Long> ids = new HashSet<>();
      Set<String> names = new HashSet<>();
      if (entries != null) {
        for (String e : entries) {
          Object v = e == null ? null : entry(e);
          if (v instanceof Long id) {
            ids.add(id);
          } else if (v instanceof String name) {
            names.add(name);
          }
        }
      }
      return new AllowedChats(ids, names);
    }

    /** A chat id (Long), a username in lower case without @ (String), or null if neither. */
    static Object entry(String raw) {
      String s = raw.strip();
      if (s.matches("-?[0-9]{1,20}")) {
        try {
          return Long.parseLong(s);
        } catch (NumberFormatException tooLarge) {
          return null;
        }
      }
      String name = s.startsWith("@") ? s.substring(1) : s;
      return name.matches("[A-Za-z][A-Za-z0-9_]{2,63}") ? name.toLowerCase(Locale.ROOT) : null;
    }

    boolean allows(JsonNode chat) {
      if (ids.isEmpty() && usernames.isEmpty()) {
        return true;
      }
      if (!chat.isObject()) {
        return false;
      }
      if (ids.contains(chat.path("id").asLong())) {
        return true;
      }
      String u = chat.path("username").asString("");
      return !u.isEmpty() && usernames.contains(u.toLowerCase(Locale.ROOT));
    }
  }
}
