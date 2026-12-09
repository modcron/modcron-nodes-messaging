// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: harnesses with the shares of such a server ({@code smallestServer()}), two of each kind at
 * once: Twilio Send with a 1600-character Body of four-byte characters and 10 media URLs of 2000
 * characters; Twilio Check Signature with a form of the largest size it reads, signed; and Twilio
 * Send whose answer is larger than a node reads (the Twilio message was sent, the answer was not).
 * Then the over-the-limit cases, refused in words. Each must end in a result or a refusal in words,
 * never an exit. Prints what happened; exits 0 when it all did, 1 otherwise.
 */
public final class TwoAtTheLimit {
  private TwoAtTheLimit() {}

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok = true;
    try (FakeTwilio s = FakeTwilio.start()) {
      s.fake.keepBodies(1024); // the stand-in counts the request's bytes without holding them
      String emoji = "😀".repeat(1600);
      List<String> media = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        media.add("https://example.com/" + "m".repeat(1979) + i);
      }
      Map<String, Object> send = Map.of("body", emoji, "mediaUrls", media, "statusCallback", "https://h.example.com/" + "s".repeat(1900));
      String formText = "Body=" + "x".repeat(Signature.MOST_CHARS - 5);
      String signature = SignatureTest.documented(FakeTwilio.TOKEN, CheckSignatureTest.URL, Signature.form(formText));
      String request = CheckSignatureTest.request(CheckSignatureTest.URL, signature, formText);

      try (NodeHarness a = s.send(send).smallestServer().start();
          NodeHarness b = s.send(send).smallestServer().start();
          NodeHarness c = CheckSignatureTest.check(Map.of(), CheckSignatureTest.account()).smallestServer().start();
          NodeHarness d = CheckSignatureTest.check(Map.of(), CheckSignatureTest.account()).smallestServer().start()) {
        a.send("{}");
        b.send("{}");
        c.send(request);
        d.send(request);
        for (NodeHarness h : new NodeHarness[] {a, b}) {
          ok &= outcome(h, "out", "Sent");
        }
        for (NodeHarness h : new NodeHarness[] {c, d}) {
          ok &= outcome(h, "out", "Checked (valid)");
        }
        for (var x : s.fake.seen("POST", FakeTwilio.PATH)) {
          System.out.println("The stand-in received " + x.size() + " bytes");
          ok &= x.size() > 1600 * 4 + 20_000; // the whole Body and every media URL, form-encoded
        }
      }
      // the answer is larger than a node reads: said as sent and maybe carried out
      s.fake.override("POST", FakeTwilio.PATH, x -> Answer.generated("", 11L << 20, "").withLength());
      try (NodeHarness a = s.send(Map.of()).smallestServer().start();
          NodeHarness b = s.send(Map.of()).smallestServer().start()) {
        a.send("{}");
        b.send("{}");
        for (NodeHarness h : new NodeHarness[] {a, b}) {
          Message err = h.poll("error", Duration.ofSeconds(120));
          String words = err == null ? null : err.error().what();
          System.out.println("Unreadable answer: " + words);
          ok &= words != null && words.contains("may have been sent") && words.contains("not sent again");
        }
      }
      s.fake.clearOverrides();
      // over the limits: refused in words, nothing sent
      int before = s.fake.seen("POST", FakeTwilio.PATH).size();
      try (NodeHarness a = s.send(Map.of("body", "{{payload.b}}")).smallestServer().start();
          NodeHarness c = CheckSignatureTest.check(Map.of(), CheckSignatureTest.account()).smallestServer().start()) {
        a.send("{\"b\":\"" + "x".repeat(1601) + "\"}");
        Message err = a.poll("error", Duration.ofSeconds(60));
        String words = err == null ? null : err.error().what();
        System.out.println("Body over the limit: " + words);
        ok &= words != null && words.contains("takes at most 1600");
        c.send(CheckSignatureTest.request(CheckSignatureTest.URL, "abc", formText + "x"));
        Message refused = c.poll("refused", Duration.ofSeconds(60));
        String why = refused == null ? null : refused.payload().path("twilio").path("refused").asString();
        System.out.println("Form over the limit: " + why);
        ok &= why != null && why.contains("at most " + Signature.MOST_CHARS);
        ok &= s.fake.seen("POST", FakeTwilio.PATH).size() == before;
      }
    }
    System.exit(ok ? 0 : 1);
  }

  /** Waits for a node's outcome: the named output, or an error in words; true when it is one of them. */
  private static boolean outcome(NodeHarness h, String output, String what) {
    Message out = h.poll(output, Duration.ofSeconds(120));
    if (out != null) {
      System.out.println(what);
      return true;
    }
    Message err = h.poll("error", Duration.ofSeconds(5));
    String words = err == null ? null : err.error().what();
    System.out.println(words == null ? "No result and no refusal: silence" : "Refused in words: " + words);
    return words != null && !words.isBlank();
  }
}
