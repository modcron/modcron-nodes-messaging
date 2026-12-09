// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.Map;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: two harnesses with the shares of such a server ({@code smallestServer()}), at once, each
 * sending an email with a 16 MiB attachment that is streamed from the attachment into the request,
 * and then one over Largest email, refused in words. Each must end in a result or a refusal in words,
 * never an exit. Prints what happened; exits 0 when it all did, 1 otherwise.
 */
public final class TwoAtTheLimit {
  static final long FILE = 16L * 1024 * 1024;

  private TwoAtTheLimit() {}

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok = true;
    try (FakeSendGrid s = FakeSendGrid.start()) {
      s.fake.keepBodies(1024); // the stand-in counts the request's bytes without holding them
      Map<String, Object> config = Map.of("allAttachments", true);
      try (NodeHarness one = s.send(config).smallestServer().start();
          NodeHarness two = s.send(config).smallestServer().start()) {
        for (NodeHarness h : new NodeHarness[] {one, two}) {
          h.send(h.message("{}").withAttachment("big.bin", "application/octet-stream", new byte[(int) FILE]));
        }
        int sent = 0;
        for (NodeHarness h : new NodeHarness[] {one, two}) {
          Message out = h.poll("out", Duration.ofSeconds(120));
          if (out != null) {
            sent++;
            System.out.println("Sent: " + out.payload().path("email").path("messageId").asString());
            continue;
          }
          Message err = h.poll("error", Duration.ofSeconds(5));
          String words = err == null ? null : err.error().what();
          System.out.println(words == null ? "No result and no refusal: silence" : "Refused in words: " + words);
          ok &= words != null && !words.isBlank();
        }
        long expected = 4 * ((FILE + 2) / 3);
        var seen = s.fake.seen("POST", "/v3/mail/send");
        for (var x : seen) {
          boolean whole = x.size() > expected && x.size() < expected + 2048;
          System.out.println("The stand-in received " + x.size() + " bytes (the attachment as base64 is " + expected + ")");
          ok &= whole;
        }
        System.out.println(sent + " of 2 sent (any other was refused in words)");
      }
      // over Largest email: refused before anything is sent
      try (NodeHarness big = s.send(Map.of("allAttachments", true, "largestEmailMib", 1)).smallestServer().start()) {
        int before = s.fake.seen("POST", "/v3/mail/send").size();
        big.send(big.message("{}").withAttachment("big.bin", "application/octet-stream", new byte[(int) FILE]));
        Message err = big.poll("error", Duration.ofSeconds(60));
        String words = err == null ? null : err.error().what();
        System.out.println("Over the limit: " + words);
        ok &= words != null && words.contains("larger than Largest email") && s.fake.seen("POST", "/v3/mail/send").size() == before;
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
