// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Twilio Check Signature on the harness, with the messages the standard HTTP In node makes
 * ({@code method, path, url, query, headers, body}); the signatures are worked out in the test.
 */
class CheckSignatureTest {
  static final String URL = "https://hooks.example.com/twilio/sms";

  static NodeHarness.Builder check(Map<String, ?> config, TwilioAccount account) {
    Map<String, Object> c = new java.util.HashMap<>(config);
    c.putIfAbsent("account", "tw");
    return NodeHarness.of(TwilioCheckSignature.class).config(c).service("tw", account);
  }

  static TwilioAccount account() {
    return new TwilioAccount(FakeTwilio.SID, FakeTwilio.TOKEN, null, null, null, null);
  }

  /** The form text as Twilio sends it. */
  static String form(String... nv) {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < nv.length; i += 2) {
      b.append(b.isEmpty() ? "" : "&").append(URLEncoder.encode(nv[i], StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(nv[i + 1], StandardCharsets.UTF_8));
    }
    return b.toString();
  }

  /** What HTTP In makes of a request. */
  static String request(String url, String signature, String body) {
    ObjectNode p = FakeTwilio.F.objectNode();
    p.put("method", "POST").put("path", "/twilio/sms").put("url", url);
    p.putObject("query");
    ObjectNode h = p.putObject("headers");
    h.put("content-type", "application/x-www-form-urlencoded");
    if (signature != null) {
      h.put("x-twilio-signature", signature);
    }
    p.put("body", body);
    return p.toString();
  }

  static String signed(String token, String url, String body) throws Exception {
    return SignatureTest.documented(token, url, body.isEmpty() ? Map.of() : Signature.form(body));
  }

  @Test
  void aSignedSmsGoesToOutParsedAndTheRequestIsKept() throws Exception {
    String body = form("MessageSid", "SM0123", "AccountSid", FakeTwilio.SID, "From", "+14155550100", "To", "+15005550006", "Body", "Hello ✓ & bye",
        "NumMedia", "2", "MediaUrl0", "https://api.example.com/m0", "MediaContentType0", "image/png", "MediaUrl1", "https://api.example.com/m1",
        "MediaContentType1", "image/jpeg", "FromCountry", "US");
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request(URL, signed(FakeTwilio.TOKEN, URL, body), body));
      Message out = h.next("out");
      JsonNode t = out.payload().path("twilio");
      assertThat(t.path("valid").asBoolean()).isTrue();
      assertThat(t.path("kind").asString()).isEqualTo("message");
      assertThat(t.path("channel").asString()).isEqualTo("sms");
      assertThat(t.path("messageSid").asString()).isEqualTo("SM0123");
      assertThat(t.path("from").asString()).isEqualTo("+14155550100");
      assertThat(t.path("to").asString()).isEqualTo("+15005550006");
      assertThat(t.path("body").asString()).isEqualTo("Hello ✓ & bye");
      assertThat(t.path("numMedia").asInt()).isEqualTo(2);
      assertThat(t.path("media").get(0).path("url").asString()).isEqualTo("https://api.example.com/m0");
      assertThat(t.path("media").get(1).path("contentType").asString()).isEqualTo("image/jpeg");
      assertThat(t.path("params").path("FromCountry").asString()).isEqualTo("US");
      assertThat(t.has("status")).isFalse();
      assertThat(out.payload().path("url").asString()).isEqualTo(URL); // the request is kept
    }
  }

  @Test
  void aWhatsappMessageAndAStatusCallbackAreToldApart() throws Exception {
    String wa = form("MessageSid", "SM1", "From", "whatsapp:+14155550100", "To", "whatsapp:+14155238886", "Body", "hi", "ProfileName", "Ada", "WaId", "14155550100", "NumMedia", "0");
    String status = form("MessageSid", "SM2", "MessageStatus", "failed", "ErrorCode", "30007", "To", "+14155550100", "From", "+15005550006", "AccountSid", FakeTwilio.SID);
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request(URL, signed(FakeTwilio.TOKEN, URL, wa), wa));
      JsonNode t = h.next("out").payload().path("twilio");
      assertThat(t.path("channel").asString()).isEqualTo("whatsapp");
      assertThat(t.path("profileName").asString()).isEqualTo("Ada");
      assertThat(t.path("waId").asString()).isEqualTo("14155550100");
      assertThat(t.path("media")).isEmpty();
      h.send(request(URL, signed(FakeTwilio.TOKEN, URL, status), status));
      t = h.next("out").payload().path("twilio");
      assertThat(t.path("kind").asString()).isEqualTo("status");
      assertThat(t.path("status").asString()).isEqualTo("failed");
      assertThat(t.path("errorCode").asString()).isEqualTo("30007");
      assertThat(t.has("body")).isFalse();
    }
  }

  @Test
  void aFieldThatRepeatsIsAnArrayUnderParams() throws Exception {
    String body = form("Tag", "b", "Tag", "a", "Body", "x");
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request(URL, signed(FakeTwilio.TOKEN, URL, body), body));
      JsonNode p = h.next("out").payload().path("twilio").path("params");
      assertThat(p.path("Tag").toString()).isEqualTo("[\"b\",\"a\"]");
      assertThat(p.path("Body").asString()).isEqualTo("x");
    }
  }

  @Test
  void aSignatureThatDoesNotMatchIsRefusedWithWordsAndTheNodeLogCountsIt() throws Exception {
    String body = form("From", "+14155550100", "Body", "hi");
    try (NodeHarness h = check(Map.of(), account()).start()) {
      // signed with another token, for another URL, for another body, and tampered after signing
      List<String> signatures = List.of(
          signed("someone-elses-token", URL, body),
          signed(FakeTwilio.TOKEN, "https://hooks.example.com/other", body),
          signed(FakeTwilio.TOKEN, URL, form("From", "+14155550100", "Body", "other")),
          "AAAA" + signed(FakeTwilio.TOKEN, URL, body).substring(4));
      for (String sig : signatures) {
        h.send(request(URL, sig, body));
        Message refused = h.next("refused");
        JsonNode t = refused.payload().path("twilio");
        assertThat(t.path("valid").asBoolean()).isFalse();
        assertThat(t.path("refused").asString()).startsWith("The X-Twilio-Signature does not match. Check that the URL is exactly the address Twilio calls")
            .contains("subaccount").contains("nothing changes the form body");
        assertThat(refused.payload().path("body").asString()).isEqualTo(body); // the request is kept
      }
      assertThat(h.log()).anyMatch(l -> l.startsWith("Refused a request: the X-Twilio-Signature does not match") && l.endsWith("(1 refused so far)"));
      assertThat(h.log()).anyMatch(l -> l.endsWith("(4 refused so far)"));
    }
  }

  @Test
  void aTamperedBodyOrUrlOfAGoodSignatureIsRefused() throws Exception {
    String body = form("From", "+14155550100", "Body", "pay 1");
    String sig = signed(FakeTwilio.TOKEN, URL, body);
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request(URL, sig, form("From", "+14155550100", "Body", "pay 1000")));
      h.next("refused");
      h.send(request(URL + "?x=1", sig, body));
      h.next("refused");
      h.send(request(URL, sig, body));
      h.next("out");
    }
  }

  @Test
  void noSignatureHeaderIsRefusedInWords() throws Exception {
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request(URL, null, form("Body", "hi")));
      assertThat(h.next("refused").payload().path("twilio").path("refused").asString())
          .startsWith("The request has no X-Twilio-Signature header, so it did not come from Twilio");
    }
  }

  @Test
  void theUrlFieldNamesTheAddressTwilioCalledWhenAProxyChangedIt() throws Exception {
    String body = form("Body", "hi");
    String sig = signed(FakeTwilio.TOKEN, "https://public.example.com/twilio/sms", body);
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request("http://10.0.0.5:8080/twilio/sms", sig, body)); // what the proxy handed the server
      h.next("refused");
    }
    try (NodeHarness h = check(Map.of("url", "https://public.example.com/twilio/{{payload.path}}"), account()).start()) {
      h.send(request("http://10.0.0.5:8080/twilio/sms", sig, body).replace("/twilio/sms\",\"url", "sms\",\"url"));
      h.next("out");
    }
  }

  @Test
  void aGetHasNoFormAndItsFieldsAreInTheUrl() throws Exception {
    String url = "https://hooks.example.com/twilio/status?MessageSid=SM9&MessageStatus=delivered";
    ObjectNode p = FakeTwilio.F.objectNode().put("method", "GET").put("url", url);
    p.putObject("headers").put("x-twilio-signature", signed(FakeTwilio.TOKEN, url, ""));
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(p.toString());
      JsonNode t = h.next("out").payload().path("twilio");
      assertThat(t.path("valid").asBoolean()).isTrue();
      assertThat(t.path("params")).isEmpty();
    }
  }

  @Test
  void aBodyThatIsJsonIsRefusedInWordsAndOneOverTheLimitToo() throws Exception {
    ObjectNode p = FakeTwilio.F.objectNode().put("method", "POST").put("url", URL);
    p.putObject("headers").put("x-twilio-signature", "abc");
    p.putObject("body").put("Body", "hi");
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(p.toString());
      assertThat(h.next("refused").payload().path("twilio").path("refused").asString())
          .contains("The body was read as JSON, not the form fields Twilio sends");
      String big = "Body=" + "x".repeat(Signature.MOST_CHARS);
      h.send(request(URL, "abc", big));
      assertThat(h.next("refused").payload().path("twilio").path("refused").asString())
          .contains("not form fields as Twilio sends them").contains("at most " + Signature.MOST_CHARS);
      StringBuilder many = new StringBuilder();
      for (int i = 0; i <= Signature.MOST_FIELDS; i++) {
        many.append("f").append(i).append("=1&");
      }
      h.send(request(URL, "abc", many.toString()));
      assertThat(h.next("refused").payload().path("twilio").path("refused").asString()).contains("more than 1000 fields");
    }
  }

  @Test
  void aWrongKindOfBodyPathOrSignaturePathIsHandledOnTheirOwn() throws Exception {
    String body = form("Body", "hi");
    ObjectNode p = FakeTwilio.F.objectNode().put("target", URL).put("sig", signed(FakeTwilio.TOKEN, URL, body)).put("raw", body);
    try (NodeHarness h = check(Map.of("url", "{{payload.target}}", "signature", "{{payload.sig}}", "bodyPath", "payload.raw", "resultPath", "payload.sms"), account()).start()) {
      h.send(p.toString());
      assertThat(h.next("out").payload().path("sms").path("body").asString()).isEqualTo("hi");
    }
  }

  @Test
  void anAccountWithoutAnAuthTokenOrNoUrlIsAnErrorNotARefusal() throws Exception {
    TwilioAccount keyOnly = new TwilioAccount(FakeTwilio.SID, null, FakeTwilio.KEY_SID, FakeTwilio.KEY_SECRET, null, null);
    try (NodeHarness h = check(Map.of(), keyOnly).start()) {
      h.send(request(URL, "abc", form("Body", "hi")));
      assertThat(h.nextError().error().what())
          .contains("has no Auth token: Twilio signs its webhooks with the Auth token of the account, and an API key's secret cannot check them")
          .doesNotContain(FakeTwilio.KEY_SECRET);
    }
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send("{\"headers\":{\"x-twilio-signature\":\"abc\"},\"body\":\"\"}");
      assertThat(h.nextError().error().what()).startsWith("There is no URL to check against");
      h.send("{\"url\":\"example.com/x\",\"headers\":{\"x-twilio-signature\":\"abc\"},\"body\":\"\"}");
      assertThat(h.nextError().error().what()).startsWith("The URL 'example.com/x' is not a whole http or https address");
    }
  }

  @Test
  void theAuthTokenIsNeverInWordsOrInWhatIsWritten() throws Exception {
    String body = form("Body", "hi");
    List<String> words = new java.util.ArrayList<>();
    try (NodeHarness h = check(Map.of(), account()).start()) {
      h.send(request(URL, "forged", body));
      Message r = h.next("refused");
      words.add(r.payload().toString());
      h.send(request(URL, signed(FakeTwilio.TOKEN, URL, body), body));
      words.add(h.next("out").payload().toString());
      // the signature the node would have wanted is not given away
      assertThat(r.payload().toString()).doesNotContain(signed(FakeTwilio.TOKEN, URL, body));
      words.addAll(h.log());
    }
    for (String w : words) {
      assertThat(w).doesNotContain(FakeTwilio.TOKEN);
    }
  }

  @Test
  void aTokenChangedOnTheServiceIsUsedFromTheNextRequestOn() throws Exception {
    String body = form("Body", "hi");
    try (NodeHarness h = check(Map.of(), new TwilioAccount(FakeTwilio.SID, "an-old-token", null, null, null, null)).start()) {
      h.send(request(URL, signed(FakeTwilio.TOKEN, URL, body), body));
      h.next("refused");
      h.send(request(URL, signed("an-old-token", URL, body), body));
      h.next("out");
    }
  }
}
