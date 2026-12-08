// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.SmallServer;
import com.modcron.node.Field;
import com.modcron.node.Message;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: in a real engine with working memory sized as a server sizes it ({@link SmallServer}),
 * two at once: Telegram In with a burst of 1,000 updates waiting, and the Telegram node's get file
 * at its limit (a 20 MiB file, its largest, over the 16 MiB share). Each must end in a result or a
 * refusal in words, never an exit; and get file, though Telegram In holds a page now and then,
 * waits to be given its memory alone and gets the file. Prints what arrived; exits 0 when Telegram
 * In sent every update once, in order, and get file gave the whole file; 1 otherwise.
 */
public final class TwoAtTheLimit {
  static final int UPDATES = 1_000;
  static final long FILE = 20L * 1024 * 1024;
  static final JsonNodeFactory F = JsonNodeFactory.instance;

  private TwoAtTheLimit() {}

  /** Sends one Modcron message at start, asking for the file. */
  @NodeType(id = "telegram-limit-once", name = "Once", category = "triggers")
  public static class Once implements TriggerNode<Once.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      ObjectNode p = host.json().objectNode();
      p.putArray("files").addObject().put("fileId", "big");
      Thread.ofVirtual().start(() -> host.emit("out", host.newMessage(p)));
    }
  }

  /** Puts an error's words in the payload, for the sink, which keeps payloads only. */
  @NodeType(id = "telegram-limit-words", name = "Words", category = "general")
  public static class Words implements ProcessNode<Words.Config> {
    public record Config(@Field String note) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      String what = in.error() == null ? "(no error)" : in.error().what();
      return Outputs.to("out", in.withPayload(host.json().objectNode().put("refused", what)));
    }
  }

  static Answer updates(FakeService.Seen s) {
    long offset = s.q("offset") == null ? 0 : Long.parseLong(s.q("offset"));
    int limit = s.q("limit") == null ? 100 : Integer.parseInt(s.q("limit"));
    ArrayNode result = F.arrayNode();
    for (long id = Math.max(offset, 1); id <= UPDATES && result.size() < limit; id++) {
      ObjectNode u = result.addObject().put("update_id", id);
      ObjectNode m = u.putObject("message");
      m.put("message_id", id).put("date", 1_765_000_000L).put("text", "update " + id);
      m.putObject("chat").put("id", 111).put("type", "private").put("first_name", "Ada");
      m.putObject("from").put("id", 111).put("is_bot", false).put("first_name", "Ada");
    }
    return FakeTelegram.ok(result);
  }

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok;
    try (FakeService fake = FakeService.start()) {
      fake.on("GET", FakeTelegram.BOT + "/getMe", s -> FakeTelegram.ok(FakeTelegram.me()));
      fake.on("GET", FakeTelegram.BOT + "/getUpdates", TwoAtTheLimit::updates);
      fake.on(
          "GET",
          FakeTelegram.BOT + "/getFile",
          s ->
              FakeTelegram.ok(
                  F.objectNode()
                      .put("file_id", "big")
                      .put("file_size", FILE)
                      .put("file_path", "documents/big.bin")));
      fake.on(
          "GET",
          FakeTelegram.FILES + "/documents/big.bin",
          s -> Answer.generated("BIG", FILE, "").withLength());
      try (SmallServer server =
          SmallServer.start(
              TelegramIn.class, Telegram.class, TelegramBot.class, Once.class, Words.class)) {
        System.out.println("Working memory: " + (server.workBytes() >> 20) + " MiB");
        server.service("bot", new TelegramBot(FakeTelegram.TOKEN, fake.base()));
        server.node("in", "telegram-in", Map.of("bot", "bot")).toSink("in", "out");
        server.node("once", "telegram-limit-once", Map.of());
        server.node(
            "get",
            "telegram",
            Map.of("bot", "bot", "operation", "get file", "downloadLimitMib", 20));
        server.node("words", "telegram-limit-words", Map.of());
        server.wire("once", "out", "get").toSink("get", "out");
        server.wire("get", "error", "words").toSink("words", "out");
        server.deploy(); // both start at once: the burst and the download
        server.awaitArrived(UPDATES + 1, Duration.ofSeconds(180));
        List<SmallServer.Arrived> arrived = server.arrived();
        long updates = 0;
        long next = 1;
        boolean inOrder = true;
        String file = "nothing";
        boolean fileOk = false;
        for (SmallServer.Arrived a : arrived) {
          if (a.payload().has("updateId")) {
            updates++;
            inOrder &= a.payload().path("updateId").asLong() == next++;
          } else if (a.payload().has("refused")) {
            file = "refused in words: " + a.payload().path("refused").asString();
            fileOk = false; // words, not an exit; but the file should have come
          } else if (a.payload().has("telegram")) {
            Long size = a.attachments().get("big.bin");
            file = "an attachment of " + size + " bytes";
            fileOk = size != null && size == FILE;
          }
        }
        System.out.println(
            "Telegram In sent " + updates + " of " + UPDATES + (inOrder ? ", in order" : ", NOT in order"));
        System.out.println("Get file gave " + file);
        ok = updates == UPDATES && inOrder && fileOk;
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
