// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.Map;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: two harnesses with the shares of such a server ({@code smallestServer()}), at once, one
 * pushing a 14 MiB file through ntfy (streamed from the attachment into the request) and one a 4 MiB
 * image through Pushover, then a file over Largest attachment, refused in words. Each must end in a
 * result or a refusal in words, never an exit. Prints what happened; exits 0 when it all did, 1 otherwise.
 */
public final class TwoAtTheLimit {
  static final long NTFY_FILE = 14L * 1024 * 1024;
  static final long PUSHOVER_FILE = 4L * 1024 * 1024;

  private TwoAtTheLimit() {}

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok = true;
    try (FakePush p = FakePush.start()) {
      p.ntfy.keepBodies(1024); // the stand-ins count the request's bytes without holding them
      p.pushover.keepBodies(1024);
      p.pushover.override("POST", "/1/messages.json", x -> com.modcron.kit.testing.FakeService.Answer.json("{\"status\":1,\"request\":\"r\"}"));
      try (NodeHarness ntfy = p.push("ntfy", Map.of("attachment", "big.bin")).smallestServer().start();
          NodeHarness pushover = p.push("pushover", Map.of("attachment", "big.png")).smallestServer().start()) {
        ntfy.send(ntfy.message("{}").withAttachment("big.bin", "application/octet-stream", new byte[(int) NTFY_FILE]));
        pushover.send(pushover.message("{}").withAttachment("big.png", "image/png", new byte[(int) PUSHOVER_FILE]));
        for (NodeHarness h : new NodeHarness[] {ntfy, pushover}) {
          Message out = h.poll("out", Duration.ofSeconds(120));
          if (out != null) {
            System.out.println("Sent: " + out.payload().path("push").path("service").asString() + " " + out.payload().path("push").path("id").asString());
            continue;
          }
          Message err = h.poll("error", Duration.ofSeconds(5));
          String words = err == null ? null : err.error().what();
          System.out.println(words == null ? "No result and no refusal: silence" : "Refused in words: " + words);
          ok &= words != null && !words.isBlank();
        }
        for (var x : p.ntfySends()) {
          System.out.println("ntfy's stand-in received " + x.size() + " bytes (the file is " + NTFY_FILE + ")");
          ok &= x.size() == NTFY_FILE;
        }
        for (var x : p.pushoverSends()) {
          System.out.println("Pushover's stand-in received " + x.size() + " bytes (the image is " + PUSHOVER_FILE + ")");
          ok &= x.size() > PUSHOVER_FILE && x.size() < PUSHOVER_FILE + 2048;
        }
      }
      // over Largest attachment: refused before anything is sent
      try (NodeHarness big = p.push("ntfy", Map.of("attachment", "big.bin", "largestAttachmentMib", 1)).smallestServer().start()) {
        int before = p.ntfySends().size();
        big.send(big.message("{}").withAttachment("big.bin", "application/octet-stream", new byte[(int) NTFY_FILE]));
        Message err = big.poll("error", Duration.ofSeconds(60));
        String words = err == null ? null : err.error().what();
        System.out.println("Over the limit: " + words);
        ok &= words != null && words.contains("larger than Largest attachment") && p.ntfySends().size() == before;
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
