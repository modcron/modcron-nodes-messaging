// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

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
import tools.jackson.databind.node.ObjectNode;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: in a real engine with working memory as a server sizes it ({@link SmallServer}), two
 * at once: Discord sending a burst of 1,000 Discord messages (each a full text and five embeds),
 * and Discord uploading a file of its default largest size (6 MiB: the most that goes through the
 * smallest server beside the burst; 8 MiB is refused by the server in words) while another file, a
 * MiB over it, is refused. Each must end in a result or a refusal in words, never an exit. Prints what
 * arrived; exits 0 when every send of the burst was made once, the file went up whole, and the
 * larger one was refused in words; 1 otherwise.
 */
public final class TwoAtTheLimit {
  static final int BURST = 1_000;
  static final long FILE = 6L * 1024 * 1024;

  /**
   * Says only that the work ends at all: a busy machine takes several times as long as a quiet
   * one, and what is still on its way then would be counted as lost.
   */
  static final Duration ENDS = Duration.ofSeconds(600);

  private TwoAtTheLimit() {}

  /** Sends a burst of Modcron messages at start. */
  @NodeType(id = "discord-limit-burst", name = "Burst", category = "triggers")
  public static class Burst implements TriggerNode<Burst.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Thread.ofVirtual()
          .start(
              () -> {
                for (int i = 1; i <= BURST; i++) {
                  ObjectNode p = host.json().objectNode();
                  p.put("n", i);
                  p.put("text", "x".repeat(1990) + i);
                  host.emit("out", host.newMessage(p));
                }
              });
    }
  }

  /** Sends two Modcron messages at start, each with a file: one of the largest size, one over it. */
  @NodeType(id = "discord-limit-files", name = "Files", category = "triggers")
  public static class Files implements TriggerNode<Files.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Thread.ofVirtual()
          .start(
              () -> {
                for (long size : new long[] {FILE, FILE + 1024 * 1024}) {
                  try (var lease = host.memory().reserve(size, ENDS)) {
                    var attachment = lease.attachment("file.bin", "application/octet-stream", new byte[(int) size]);
                    ObjectNode p = host.json().objectNode().put("size", size);
                    // as a real trigger does: when the flow is backed up, wait and offer it again
                    for (int tries = 0; ; tries++) {
                      try {
                        host.emit("out", host.newMessage(p).withAttachment(attachment));
                        break;
                      } catch (com.modcron.node.Overloaded busy) {
                        if (tries > ENDS.toSeconds() * 10) {
                          throw busy;
                        }
                        Thread.sleep(100);
                      }
                    }
                  } catch (Exception e) {
                    host.log().error("The file of " + size + " bytes could not be made: " + e.getMessage());
                  }
                }
              });
    }
  }

  /** Puts an error's words in the payload, for the sink, which keeps payloads only. */
  @NodeType(id = "discord-limit-words", name = "Words", category = "general")
  public static class Words implements ProcessNode<Words.Config> {
    public record Config(@Field String note) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      String what = in.error() == null ? "(no error)" : in.error().what();
      return Outputs.to("out", in.withPayload(host.json().objectNode().put("refused", what).put("size", in.payload().path("size").asLong())));
    }
  }

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok;
    try (FakeService fake = FakeService.start()) {
      fake.keepBodies(64 * 1024);
      fake.on("GET", FakeDiscord.HOOK, s -> Answer.json("{\"id\":\"1\",\"name\":\"Test hook\"}"));
      fake.on("POST", FakeDiscord.HOOK, s -> Answer.json("{\"id\":\"9\",\"size\":" + s.size() + "}"));
      try (SmallServer server =
          SmallServer.start(
              DiscordIn.class, Discord.class, DiscordWebhook.class, Burst.class, Files.class, Words.class)) {
        System.out.println("Working memory: " + (server.workBytes() >> 20) + " MB");
        server.service("hook", new DiscordWebhook(fake.base() + FakeDiscord.HOOK));
        server.node("burst", "discord-limit-burst", Map.of());
        server.node(
            "send",
            "discord",
            Map.of(
                "via", "webhook",
                "webhook", "hook",
                "content", "{{payload.text}}",
                "embeds",
                List.of(
                    Map.of("title", "One {{payload.n}}", "description", "d".repeat(500), "fields", "a | b\nc | d"),
                    Map.of("title", "Two", "description", "d".repeat(500)),
                    Map.of("title", "Three", "description", "d".repeat(500)),
                    Map.of("title", "Four", "description", "d".repeat(500)),
                    Map.of("title", "Five", "description", "d".repeat(500)))));
        server.wire("burst", "out", "send").toSink("send", "out");
        server.node("files", "discord-limit-files", Map.of());
        server.node(
            "upload",
            "discord",
            Map.of("via", "webhook", "webhook", "hook", "content", "a file", "attachment", "file.bin"));
        server.node("words", "discord-limit-words", Map.of());
        server.wire("files", "out", "upload").toSink("upload", "out");
        server.wire("upload", "error", "words").toSink("words", "out");
        server.deploy(); // both start at once
        server.awaitArrived(BURST + 2, ENDS);
        long sent = 0;
        boolean fileOk = false;
        String refused = "nothing";
        for (SmallServer.Arrived a : server.arrived()) {
          if (a.payload().has("n") && a.payload().has("discord")) {
            sent++;
          } else if (a.payload().has("refused")) {
            refused = a.payload().path("refused").asString();
            System.out.println("Refused (size " + a.payload().path("size").asLong() + "): " + refused);
          } else if (a.payload().has("discord")) {
            System.out.println("The file's result: " + a.payload().path("discord") + " " + a.attachments());
            fileOk = a.payload().path("discord").path("size").asLong() > FILE;
          }
        }
        System.out.println("Arrived: " + server.arrived().size() + ", fake saw " + fake.seen("POST", FakeDiscord.HOOK).size() + " posts");
        boolean refusedOk = refused.contains("this node uploads at most 6 MB");
        System.out.println("Discord sent " + sent + " of " + BURST);
        System.out.println("The file of 6 MB went up whole: " + fileOk);
        System.out.println("The file over it: " + refused);
        ok = sent == BURST && fileOk && refusedOk && fake.seen("POST", FakeDiscord.HOOK).size() == BURST + 1;
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
