// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stand-ins for the three services on the kit's {@link FakeService}: Pushover's
 * {@code POST /1/messages.json}, ntfy's {@code POST /<topic>} and Gotify's {@code POST /message}.
 * None of the real services is ever called, and no token here is real.
 */
final class FakePush implements AutoCloseable {
  /** Of the shape Pushover gives (30 letters and digits); not real. */
  static final String PO_TOKEN = "T0kenNotRealNotRealNotReal0123";

  static final String PO_USER = "U5erKeyNotRealNotRealNotReal01";
  static final String NTFY_TOKEN = "tk_notarealtokennotarealtoken1234";
  static final String GOTIFY_TOKEN = "Gnotarealtoken.1";
  static final String TOPIC = "alerts-test";
  static final JsonMapper JSON = JsonMapper.builder().build();

  final FakeService pushover;
  final FakeService ntfy;
  final FakeService gotify;
  private final AtomicInteger ids = new AtomicInteger();

  private FakePush() throws IOException {
    pushover = FakeService.start();
    ntfy = FakeService.start();
    gotify = FakeService.start();
    pushover.on("POST", "/1/messages.json", s -> {
      String body = "{\"status\":1,\"request\":\"po-" + ids.incrementAndGet() + "\"";
      if ("2".equals(form(s).get("priority"))) {
        body += ",\"receipt\":\"rc-1\"";
      }
      return Answer.json(body + "}");
    });
    ntfy.on("POST", "/" + TOPIC, s -> Answer.json("{\"id\":\"nt-" + ids.incrementAndGet() + "\",\"event\":\"message\",\"topic\":\"" + TOPIC + "\"}"));
    gotify.on("POST", "/message", s -> Answer.json("{\"id\":" + ids.incrementAndGet() + ",\"appid\":1}"));
  }

  static FakePush start() throws IOException {
    return new FakePush();
  }

  PushoverAccount pushoverAccount() {
    return new PushoverAccount(PO_TOKEN, PO_USER, null, pushover.base());
  }

  NtfyServer ntfyServer() {
    return new NtfyServer(ntfy.base(), TOPIC, null, null, null);
  }

  GotifyServer gotifyServer() {
    return new GotifyServer(gotify.base(), GOTIFY_TOKEN);
  }

  /** The simple fields of a multipart form, by name. */
  static Map<String, String> form(Seen s) {
    Map<String, String> out = new LinkedHashMap<>();
    Matcher m = Pattern.compile("name=\"([^\"]+)\"\r\n\r\n(.*?)\r\n--", Pattern.DOTALL).matcher(s.text());
    while (m.find()) {
      out.put(m.group(1), m.group(2));
    }
    return out;
  }

  static JsonNode json(Seen s) {
    return JSON.readTree(s.text());
  }

  List<Seen> pushoverSends() {
    return pushover.seen("POST", "/1/messages.json");
  }

  List<Seen> ntfySends() {
    return ntfy.seen("POST", "/" + TOPIC);
  }

  List<Seen> gotifySends() {
    return gotify.seen("POST", "/message");
  }

  int total() {
    return pushover.seen().size() + ntfy.seen().size() + gotify.seen().size();
  }

  @Override
  public void close() {
    pushover.close();
    ntfy.close();
    gotify.close();
  }

  /** A harness for Push set to a service, with the services "po", "nt" and "gf". */
  NodeHarness.Builder push(String service, Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.put("service", service);
    c.putIfAbsent("pushover", "po");
    c.putIfAbsent("ntfy", "nt");
    c.putIfAbsent("gotify", "gf");
    c.putIfAbsent("text", "Backup finished");
    return NodeHarness.of(Push.class).config(c).service("po", pushoverAccount()).service("nt", ntfyServer()).service("gf", gotifyServer());
  }

  /** A harness for Push set to a service, with all three services at one address (for a server that is not the fake). */
  static NodeHarness.Builder pushAt(String base, String service, Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.put("service", service);
    c.putIfAbsent("pushover", "po");
    c.putIfAbsent("ntfy", "nt");
    c.putIfAbsent("gotify", "gf");
    c.putIfAbsent("text", "Backup finished");
    return NodeHarness.of(Push.class)
        .config(c)
        .service("po", new PushoverAccount(PO_TOKEN, PO_USER, null, base))
        .service("nt", new NtfyServer(base, TOPIC, null, null, null))
        .service("gf", new GotifyServer(base, GOTIFY_TOKEN));
  }
}
