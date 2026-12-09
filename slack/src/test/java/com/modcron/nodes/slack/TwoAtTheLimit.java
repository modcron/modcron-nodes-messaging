// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import com.modcron.node.HttpReply;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: two harnesses with the shares of such a server ({@code smallestServer()}), at once:
 * Slack In taking a burst of 1,000 signed events from 8 callers, and Slack Send uploading a 12 MiB
 * file (streamed from its attachment) and then posting. Each must end in a result or a refusal in
 * words, never an exit. A caller told 503 (the flow is backed up) sends again, as Slack does; every
 * event must arrive once and the file whole. Prints what happened; exits 0 when it all did, 1
 * otherwise.
 */
public final class TwoAtTheLimit {
  static final int EVENTS = 1_000;
  static final long FILE = 12L * 1024 * 1024;

  private TwoAtTheLimit() {}

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok;
    try (FakeSlack s = FakeSlack.start()) {
      s.fake.keepBodies(1024); // the fake counts an upload's bytes without holding them
      try (NodeHarness in = s.in(Map.of("events", java.util.List.of("message"))).smallestServer().start();
          NodeHarness send =
              s.send(Map.of("operation", "upload file", "attachment", "big.bin", "channel", "C0123ABCD"))
                  .smallestServer()
                  .start()) {
        ExecutorService callers = Executors.newFixedThreadPool(8);
        AtomicInteger busy = new AtomicInteger();
        Set<String> taken = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.List<Future<?>> done = new java.util.ArrayList<>();
        for (int i = 0; i < EVENTS; i++) {
          String id = "Ev" + i;
          done.add(
              callers.submit(
                  (java.util.concurrent.Callable<Void>) () -> {
                    String body =
                        SlackInTest.callback(id, SlackInTest.message("event " + id + " " + "x".repeat(2_000)));
                    for (int tries = 0; tries < 600; tries++) {
                      HttpReply r = SlackInTest.post(in, body);
                      if (r.status() == 200) {
                        taken.add(id);
                        return null;
                      }
                      if (r.status() != 503) {
                        throw new IllegalStateException("answered " + r.status());
                      }
                      busy.incrementAndGet();
                      Thread.sleep(20);
                    }
                    return null;
                  }));
        }
        // the upload, at the same time
        byte[] bytes = new byte[(int) FILE];
        Message m = send.message("{\"channel\":\"C0123ABCD\"}").withAttachment("big.bin", "application/octet-stream", bytes);
        send.send(m);
        Message out = null;
        String uploaded;
        try {
          out = send.next("out", Duration.ofSeconds(120));
          uploaded = "shared (" + out.payload().path("slack").path("files").size() + " file)";
        } catch (AssertionError e) {
          uploaded = "no result: " + e.getMessage();
        }
        String refusal = null;
        if (out == null) {
          Message err = send.poll("error", Duration.ofSeconds(5));
          refusal = err == null ? null : err.error().what();
          if (refusal != null) {
            uploaded = "refused in words: " + refusal;
          }
        }
        for (Future<?> f : done) {
          f.get(300, TimeUnit.SECONDS);
        }
        callers.shutdown();
        in.awaitHandled(0);
        Set<String> arrived = new HashSet<>();
        int total = 0;
        for (Message e : in.received("out")) {
          total++;
          JsonNode p = e.payload();
          arrived.add(p.path("eventId").asString());
        }
        long bytesSeen = s.fake.seen("POST", "/upload/F123").stream().mapToLong(x -> x.size()).sum();
        System.out.println("Slack In took " + taken.size() + " of " + EVENTS + " events, sent " + total
            + " Modcron messages (" + arrived.size() + " different); callers were told 503 " + busy.get() + " times");
        System.out.println("Upload: " + uploaded + "; Slack's stand-in received " + bytesSeen + " bytes of " + FILE);
        boolean eventsOk = taken.size() == EVENTS && total == EVENTS && arrived.size() == EVENTS;
        boolean fileOk = out != null && bytesSeen == FILE;
        // a refusal in words is also an acceptable end for the upload on the smallest server, never silence
        boolean fileWords = out == null && refusal != null && !refusal.isBlank();
        ok = eventsOk && (fileOk || fileWords);
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
