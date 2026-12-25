// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.node.ObjectNode;

/**
 * Two flows at once in one engine, two accounts each with a Mail In, and Send Email sending to
 * both at the same time: each Mail In must emit exactly the mail sent to its own account, once,
 * and every send end in a result or a refusal in words. Run in this JVM by {@link TwoFlowsTest},
 * and by {@link LimitTest} in a JVM of its own at 128 MB, the smallest server, with large mails
 * (two read at once need more working memory than such a server has: one waits, in words) and one
 * mail larger than such a server can read (its header only, in words). The test mail server runs
 * in the calling JVM; its ports are the arguments.
 *
 * <p>Exits 0 when all went as it should, 1 otherwise; prints what arrived.
 */
public final class TwoAtOnce {
  private TwoAtOnce() {}

  /** Sends its config's mails at start, each as a Modcron message for Send Email. */
  @NodeType(id = "email-test-once", name = "Once", category = "triggers")
  public static class Once implements TriggerNode<Once.Config> {
    public record Config(@Field Integer small, @Field Integer bigBytes, @Field Integer bigs) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Config c = host.config();
      Thread.ofVirtual()
          .start(
              () -> {
                for (int i = 0; i < c.small(); i++) {
                  ObjectNode p = host.json().objectNode();
                  String to = i % 2 == 0 ? TestMail.ADA : TestMail.BOB;
                  p.put("to", to).put("subject", "small " + i + " for " + to);
                  host.emit("out", host.newMessage(p));
                }
                for (int i = 0; i < c.bigs(); i++) {
                  ObjectNode p = host.json().objectNode();
                  String to = i % 2 == 0 ? TestMail.ADA : TestMail.BOB;
                  p.put("to", to).put("subject", "big " + i + " for " + to);
                  byte[] data = new byte[c.bigBytes()];
                  for (int j = 0; j < data.length; j++) {
                    data[j] = (byte) (j * 7 + i);
                  }
                  host.emit("out", host.newMessage(p).withAttachment("data.bin", "application/octet-stream", data));
                }
              });
    }
  }

  /** Puts an error's words in the payload, for the sink, which keeps payloads only. */
  @NodeType(id = "email-test-words", name = "Words", category = "general")
  public static class Words implements ProcessNode<Words.Config> {
    public record Config(@Field String note) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      String what = in.error() == null ? "(no error)" : in.error().what();
      return Outputs.to("out", in.withPayload(host.json().objectNode().put("refused", what)));
    }
  }

  static EmailAccount account(String user, int smtp, int imap) {
    return new EmailAccount("127.0.0.1", "none", imap, "127.0.0.1", "none", smtp, user, TestMail.PASSWORD, null, null, false);
  }

  /**
   * Args: smtp port, imap port, small mails, big mail bytes, big mails, extra mails delivered by
   * the caller (huge ones, for Mail In), seconds to wait.
   */
  public static void main(String[] args) throws Exception {
    int smtp = Integer.parseInt(args[0]);
    int imap = Integer.parseInt(args[1]);
    int small = Integer.parseInt(args[2]);
    int bigBytes = Integer.parseInt(args[3]);
    int bigs = Integer.parseInt(args[4]);
    int extra = Integer.parseInt(args[5]);
    int seconds = Integer.parseInt(args[6]);
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    Runnable huge =
        () -> {
          try {
            for (int i = 0; i < extra; i++) {
              TestMail.streamHuge(smtp, TestMail.ADA, "huge " + i, 12 * 1024 * 1024);
            }
          } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
          }
        };
    System.exit(run(smtp, imap, small, bigBytes, bigs, extra, seconds, huge) ? 0 : 1);
  }

  /**
   * Runs it; {@code ready} (if any) runs once both Mail In have saved their first place, before
   * any mail is sent.
   */
  static boolean run(int smtp, int imap, int small, int bigBytes, int bigs, int extra, int seconds, Runnable ready)
      throws Exception {
    try (SmallServer server =
        SmallServer.start(MailIn.class, SendEmail.class, EmailAccount.class, Once.class, Words.class)) {
      System.out.println("Working memory: " + (server.workBytes() >> 20) + " MB");
      server.service("ada", account(TestMail.ADA, smtp, imap));
      server.service("bob", account(TestMail.BOB, smtp, imap));
      server.node("inA", "email-in", Map.of("account", "ada")).toSink("inA", "out");
      server.node("inB", "email-in", Map.of("account", "bob")).toSink("inB", "out");
      server.deploy();
      // both Mail In first, so each reads from before the first mail
      long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while (!(placed(server, "inA") && placed(server, "inB"))) {
        if (System.nanoTime() > end) {
          System.out.println("Mail In did not start within 30 s");
          return false;
        }
        Thread.sleep(50);
      }
      Thread.sleep(300);
      if (ready != null) {
        ready.run();
      }
      Map<String, Object> send = new HashMap<>();
      send.put("account", "ada");
      send.put("to", "{{payload.to}}");
      send.put("subject", "{{payload.subject}}");
      send.put("text", "sent at once");
      send.put("allAttachments", true);
      server.node("once", "email-test-once", Map.of("small", small, "bigBytes", bigBytes, "bigs", bigs));
      server.node("send", "email-send", send);
      server.node("words", "email-test-words", Map.of());
      server.wire("once", "out", "send").toSink("send", "out");
      server.wire("send", "error", "words").toSink("words", "out");
      server.deploy(); // the Mail In nodes are unchanged: they keep reading
      int expected = 2 * (small + bigs) + extra;
      long t0 = System.nanoTime();
      boolean all = server.awaitArrived(expected, Duration.ofSeconds(seconds));
      System.out.println(
          (all ? "All " : "Not all: ") + server.arrived().size() + " of " + expected + " arrived after "
              + Duration.ofNanos(System.nanoTime() - t0).toSeconds() + " s");
      Thread.sleep(500);
      List<SmallServer.Arrived> arrived = server.arrived();
      int sent = 0;
      int refused = 0;
      int toAda = 0;
      int toBob = 0;
      int wrong = 0;
      int headerOnly = 0;
      java.util.Set<String> subjects = new java.util.HashSet<>();
      int repeated = 0;
      for (SmallServer.Arrived a : arrived) {
        var p = a.payload();
        if (p.has("refused")) {
          refused++;
          System.out.println("Refused in words: " + p.path("refused").asString());
        } else if (p.has("email")) {
          sent++;
        } else if (p.has("uid")) {
          String to = p.path("to").get(0).path("address").asString();
          String subject = p.path("subject").asString();
          if (!subjects.add(to + "/" + subject)) {
            repeated++;
          }
          if (p.has("notFetched")) {
            headerOnly++;
            System.out.println("Header only, in words: " + p.path("notFetched").asString());
          }
          if (subject.startsWith("big") && !p.has("notFetched")) {
            Long size = a.attachments().get("data.bin");
            if (size == null || size != bigBytes) {
              System.out.println("A big mail came with " + size + " bytes, not " + bigBytes);
              wrong++;
            }
          }
          boolean ada = subject.endsWith(TestMail.ADA) || subject.startsWith("huge");
          if (to.equals(TestMail.ADA)) toAda++;
          else toBob++;
          if (!subject.endsWith(to) && !subject.startsWith("huge")) {
            wrong++;
          }
          if (ada != to.equals(TestMail.ADA)) {
            wrong++;
          }
        }
      }
      System.out.println(
          "Sent " + sent + ", refused " + refused + "; Mail In: " + toAda + " for Ada, " + toBob
              + " for Bob, " + headerOnly + " header only, " + wrong + " wrong, " + repeated + " repeated");
      // a server with little memory reads a mail that large as its header only, in words; with room for it, whole
      boolean hugeAsExpected = Runtime.getRuntime().maxMemory() > (400L << 20) ? headerOnly <= extra : headerOnly == extra;
      boolean ok = sent == small + bigs && refused == 0
          && toAda + toBob == small + bigs + extra && wrong == 0 && repeated == 0 && hugeAsExpected;
      if (!ok) {
        for (String n : List.of("inA", "inB")) {
          for (var l : server.engine().operate().log(new com.modcron.engine.LogQuery(null, null, null, n, null, 100, null))) {
            System.out.println(l);
          }
        }
      }
      return sent == small + bigs && refused == 0 && toAda + toBob == small + bigs + extra
          && wrong == 0 && repeated == 0 && hugeAsExpected;
    }
  }

  private static boolean placed(SmallServer server, String node) {
    try {
      var ctx = server.engine().operate().context(com.modcron.node.Context.Level.NODE, node);
      return ctx != null && ctx.toString().contains("uidValidity");
    } catch (RuntimeException e) {
      return false;
    }
  }
}
