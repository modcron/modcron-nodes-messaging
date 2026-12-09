// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.node.HttpReply;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.ArrayList;
import java.util.List;

/**
 * The limit test's work for Discord In, run by {@link LimitTest} in a JVM of its own at 128 MB, the
 * smallest server (working memory as a server sizes it): 1,000 signed interactions, 8 at a time,
 * each with 20 KiB of options, sent to the endpoint. Each must be answered (thinking, or 503 in
 * words when the flow is backed up), never an exit; and each one answered thinking must arrive in
 * the flow once. Exits 0 when every answer was one of those and the count of the answered ones
 * matches what arrived; 1 otherwise.
 */
public final class InAtTheLimit {
  static final int REQUESTS = 1_000;

  private InAtTheLimit() {}

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    Signer discord = new Signer();
    long now = java.time.Instant.parse("2026-12-09T10:00:00Z").getEpochSecond();
    String filler = "y".repeat(20 * 1024);
    boolean ok;
    try (NodeHarness h =
        NodeHarness.of(DiscordIn.class)
            .config(Map.of("app", "app", "path", "/discord"))
            .service("app", new DiscordApp(discord.publicKeyHex(), null, null))
            .startingAt(java.time.Instant.parse("2026-12-09T10:00:00Z"))
            .smallestServer()
            .start()) {
      ExecutorService pool = Executors.newFixedThreadPool(8);
      List<Future<Integer>> answers = new ArrayList<>();
      for (int i = 1; i <= REQUESTS; i++) {
        String body =
            "{\"id\":\"" + i + "\",\"application_id\":\"333\",\"type\":2,\"token\":\"tok-abcdefgh\",\"guild_id\":\"4\","
                + "\"channel_id\":\"2\",\"user\":{\"id\":\"9\",\"username\":\"ada\"},\"data\":{\"name\":\"say\",\"type\":1,"
                + "\"options\":[{\"name\":\"text\",\"type\":3,\"value\":\"" + filler + "\"}]}}";
        answers.add(
            pool.submit(
                () -> {
                  HttpReply r =
                      h.http(
                          "POST",
                          "/discord",
                          discord.headers(now, body),
                          body.getBytes(StandardCharsets.UTF_8),
                          Duration.ofSeconds(60));
                  return r.status();
                }));
      }
      int thinking = 0;
      int busy = 0;
      int other = 0;
      for (Future<Integer> f : answers) {
        int status = f.get();
        if (status == 200) {
          thinking++;
        } else if (status == 503) {
          busy++;
        } else {
          other++;
        }
      }
      pool.shutdown();
      int arrived = 0;
      while (h.poll("out", Duration.ofMillis(500)) != null) {
        arrived++;
      }
      System.out.println("Answered thinking " + thinking + ", busy (503) " + busy + ", other " + other);
      System.out.println("Arrived in the flow: " + arrived);
      ok = other == 0 && thinking + busy == REQUESTS && arrived == thinking;
    }
    System.exit(ok ? 0 : 1);
  }
}
