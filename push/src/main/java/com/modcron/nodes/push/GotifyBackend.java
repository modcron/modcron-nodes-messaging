// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.CallFailed;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Why;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Gotify: {@code POST /message} with the application token in X-Gotify-Key and a JSON body. */
final class GotifyBackend implements Backend {
  static final String PATH = "/message";

  private final GotifyServer g;
  private final String service;

  GotifyBackend(GotifyServer g, String service) {
    this.g = g;
    this.service = service;
  }

  @Override
  public String name() {
    return "Gotify";
  }

  @Override
  public KitHttp client(NodeHost<?> host, int tries) throws NodeError {
    if (g.token().isEmpty()) {
      throw new NotSetUp("Gotify is not set up yet: the service '" + service + "' needs its App token.");
    }
    if (!g.token().matches("[A-Za-z0-9._~-]{4,100}")) {
      throw new NodeError("The App token of the Gotify service '" + service
          + "' is not one Gotify gives (letters, digits and a few signs only): copy it again from the application's"
          + " page under Apps");
    }
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, g.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError("The server of the Gotify service '" + service + "': " + Why.of(e));
    }
    return kit.service("Gotify")
        .secretHeader("X-Gotify-Key", g.token())
        .secret(g.token())
        .maxTries(tries)
        .timeout(Push.answerWithin)
        .errorWords(Words::gotify)
        .build();
  }

  @Override
  public Outgoing prepare(Note n) throws NodeError {
    if (n.attachment() != null) {
      throw new NodeError("Gotify takes no attachment: a push through it is text, a title and a link. Leave Attachment"
          + " empty, or push through ntfy or Pushover; nothing was sent");
    }
    if (!n.linkTitle().isEmpty()) {
      throw new NodeError("Gotify has no link title: leave Link title empty (it is for Pushover); nothing was sent");
    }
    ObjectNode body = Support.F.objectNode();
    if (!n.title().isEmpty()) {
      body.put("title", n.title());
    }
    body.put("message", n.text());
    body.put("priority", n.level().gotify);
    if (!n.link().isEmpty()) {
      body.putObject("extras").putObject("client::notification").putObject("click").put("url", n.link());
    }
    ObjectNode shown = Support.F.objectNode();
    shown.put("simulated", true).put("service", "gotify").put("method", "POST");
    shown.put("address", g.server() + PATH);
    shown.putObject("headers").put("X-Gotify-Key", "••••••••").put("Content-Type", "application/json");
    shown.set("body", body);
    return new Outgoing(KitRequest.post(PATH).json(body), shown, body.toString().length());
  }

  @Override
  public ObjectNode result(KitAnswer answer) throws NodeError {
    ObjectNode r = Support.F.objectNode();
    r.put("service", "gotify");
    JsonNode j = Push.read(answer, name());
    if (j != null && j.has("id")) {
      r.put("id", String.valueOf(j.path("id").asLong()));
    }
    return r;
  }

  @Override
  public boolean signInRefused(CallFailed f) {
    return f.kind() == CallFailed.Kind.SIGN_IN_REFUSED;
  }
}
