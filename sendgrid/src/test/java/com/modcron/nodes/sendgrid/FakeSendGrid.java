// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * A stand-in for SendGrid's web API on the kit's {@link FakeService}: {@code POST /v3/mail/send}
 * answers 202 with an X-Message-Id. The real SendGrid is never called, and no key here is real.
 */
final class FakeSendGrid implements AutoCloseable {
  /** A key of the shape SendGrid gives; not a real one (split so no scanner takes it for one). */
  static final String KEY = "SG" + ".testKeyNotReal0123456789." + "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG";

  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String TEMPLATE = "d-0123456789abcdef0123456789abcdef";

  final FakeService fake;
  private final AtomicInteger ids = new AtomicInteger();

  private FakeSendGrid() throws IOException {
    fake = FakeService.start();
    fake.on("POST", "/v3/mail/send", s -> Answer.status(202, "").header("X-Message-Id", "msg-" + ids.incrementAndGet()));
  }

  static FakeSendGrid start() throws IOException {
    return new FakeSendGrid();
  }

  String base() {
    return fake.base();
  }

  SendGridAccount account() {
    return new SendGridAccount(KEY, "global", "notices@example.com", "Notices", base());
  }

  /** SendGrid's refusal: this status and {"errors":[{message, field}]}. */
  static Answer refused(int status, String message, String field) {
    var root = F.objectNode();
    var e = root.putArray("errors").addObject().put("message", message);
    if (field != null) {
      e.put("field", field);
    }
    return Answer.status(status, root.toString()).header("Content-Type", "application/json");
  }

  static Answer throttled(int seconds) {
    return Answer.status(429, "{\"errors\":[{\"message\":\"too many requests\"}]}")
        .header("Content-Type", "application/json")
        .header("Retry-After", Integer.toString(seconds));
  }

  static JsonNode body(Seen s) {
    return JSON.readTree(s.text());
  }

  /** The JSON bodies the sends carried. */
  List<JsonNode> sends() {
    return fake.seen("POST", "/v3/mail/send").stream().map(FakeSendGrid::body).toList();
  }

  @Override
  public void close() {
    fake.close();
  }

  /** A harness for SendGrid Send with the account service "sg". */
  NodeHarness.Builder send(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("account", "sg");
    c.putIfAbsent("to", "ada@example.com");
    c.putIfAbsent("subject", "Hello");
    c.putIfAbsent("text", "Hi Ada");
    return NodeHarness.of(SendGridSend.class).config(c).service("sg", account());
  }

  /** A harness for SendGrid Send with the account service "sg" at another address (a server that is not the fake). */
  static NodeHarness.Builder sendAt(String base, Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("account", "sg");
    c.putIfAbsent("to", "ada@example.com");
    c.putIfAbsent("subject", "Hello");
    c.putIfAbsent("text", "Hi Ada");
    return NodeHarness.of(SendGridSend.class)
        .config(c)
        .service("sg", new SendGridAccount(KEY, "global", "notices@example.com", "Notices", base));
  }
}
