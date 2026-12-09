// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * A stand-in for Twilio's web API on the kit's {@link FakeService}: {@code POST
 * /2010-04-01/Accounts/{sid}/Messages.json} answers 201 with the Twilio message. The real Twilio is
 * never called, and no SID, token or key here is real.
 */
final class FakeTwilio implements AutoCloseable {
  /** Of the shape Twilio gives; not real ones. */
  static final String SID = "AC" + "00112233445566778899aabbccddeeff";
  static final String TOKEN = "testAuthToken" + "NotReal0123456789";
  static final String KEY_SID = "SK" + "ffeeddccbbaa99887766554433221100";
  static final String KEY_SECRET = "testKeySecret" + "NotReal9876543210";
  static final String SERVICE = "MG" + "0123456789abcdef0123456789abcdef";
  static final String PATH = "/2010-04-01/Accounts/" + SID + "/Messages.json";

  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();

  final FakeService fake;
  private final AtomicInteger ids = new AtomicInteger();

  private FakeTwilio() throws IOException {
    fake = FakeService.start();
    fake.on("POST", PATH, s -> created(s, "SM" + String.format("%032x", ids.incrementAndGet())));
  }

  static FakeTwilio start() throws IOException {
    return new FakeTwilio();
  }

  String base() {
    return fake.base();
  }

  TwilioAccount account() {
    return new TwilioAccount(SID, TOKEN, null, null, "+15005550006", base());
  }

  /** Twilio's 201 for a Twilio message it took: queued, with the fields it echoes. */
  static Answer created(Seen s, String sid) {
    Map<String, List<String>> f = form(s);
    var o = F.objectNode();
    o.put("sid", sid);
    o.put("status", "queued");
    o.put("to", first(f, "To"));
    if (f.containsKey("From")) {
      o.put("from", first(f, "From"));
      o.putNull("messaging_service_sid");
    } else {
      o.putNull("from");
      o.put("messaging_service_sid", first(f, "MessagingServiceSid"));
    }
    o.put("num_segments", "1");
    o.putNull("error_code");
    return Answer.status(201, o.toString()).header("Content-Type", "application/json");
  }

  /** Twilio's refusal: this status and {code, message, more_info, status}. */
  static Answer refused(int status, int code, String message) {
    var o = F.objectNode();
    o.put("code", code);
    o.put("message", message);
    o.put("more_info", "https://www.twilio.com/docs/errors/" + code);
    o.put("status", status);
    return Answer.status(status, o.toString()).header("Content-Type", "application/json");
  }

  static Answer throttled(int seconds) {
    return refused(429, 20429, "Too many requests").header("Retry-After", Integer.toString(seconds));
  }

  static Map<String, List<String>> form(Seen s) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (String part : s.text().split("&")) {
      if (part.isEmpty()) {
        continue;
      }
      int eq = part.indexOf('=');
      out.computeIfAbsent(URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8), k -> new ArrayList<>())
          .add(URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
    }
    return out;
  }

  static String first(Map<String, List<String>> f, String name) {
    List<String> v = f.get(name);
    return v == null ? null : v.getFirst();
  }

  /** The form fields the sends carried. */
  List<Map<String, List<String>>> sends() {
    return fake.seen("POST", PATH).stream().map(FakeTwilio::form).toList();
  }

  @Override
  public void close() {
    fake.close();
  }

  /** A harness for Twilio Send with the account service "tw". */
  NodeHarness.Builder send(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("account", "tw");
    c.putIfAbsent("to", "+14155550100");
    c.putIfAbsent("body", "Hi Ada");
    return NodeHarness.of(TwilioSend.class).config(c).service("tw", account());
  }
}
