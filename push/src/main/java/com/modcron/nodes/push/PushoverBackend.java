// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.kit.CallFailed;
import com.modcron.kit.NotSetUp;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.Multipart;
import com.modcron.kit.Why;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Pushover: {@code POST /1/messages.json}, a form with the tokens in it, and an image as a file part. */
final class PushoverBackend implements Backend {
  static final String PATH = "/1/messages.json";
  static final int MOST_TEXT = 1024;
  static final int MOST_TITLE = 250;
  static final int MOST_LINK = 512;
  static final int MOST_LINK_TITLE = 100;
  static final long MOST_ATTACHMENT = 5L * Support.MIB;

  private final PushoverAccount a;
  private final String service;

  PushoverBackend(PushoverAccount a, String service) {
    this.a = a;
    this.service = service;
  }

  @Override
  public String name() {
    return "Pushover";
  }

  /** Checks an account's tokens for their shape (never quoting them); the words name the service. */
  static void check(PushoverAccount a, String service) throws NodeError {
    if (a.token().isEmpty()) {
      throw new NotSetUp("Pushover is not set up yet: the service '" + service + "' needs its App token.");
    }
    if (a.user().isEmpty()) {
      throw new NotSetUp("Pushover is not set up yet: the service '" + service + "' needs its User key.");
    }
    if (!a.token().matches("[A-Za-z0-9]{30}")) {
      throw new NodeError(
          "The App token of the Pushover service '" + service + "' is not one Pushover gives (30 letters and"
              + " digits): copy it again from your application's page at pushover.net");
    }
    if (!a.user().matches("[A-Za-z0-9]{30}")) {
      throw new NodeError(
          "The User key of the Pushover service '" + service + "' is not one Pushover gives (30 letters and"
              + " digits): copy it from the Pushover home page");
    }
  }

  @Override
  public KitHttp client(NodeHost<?> host, int tries) throws NodeError {
    check(a, service);
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, a.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError("The API server of the Pushover service: " + Why.of(e));
    }
    return kit.service("Pushover")
        .secret(a.token())
        .secret(a.user())
        .maxTries(tries)
        .timeout(Push.answerWithin)
        .errorWords(Words::pushover)
        .build();
  }

  @Override
  public Outgoing prepare(Note n) throws NodeError {
    check(a, service);
    if (n.text().codePointCount(0, n.text().length()) > MOST_TEXT) {
      throw new NodeError("The text is " + n.text().codePointCount(0, n.text().length())
          + " characters; Pushover takes at most " + MOST_TEXT + "; nothing was sent");
    }
    cap("The title", n.title(), MOST_TITLE);
    cap("The link", n.link(), MOST_LINK);
    cap("The link title", n.linkTitle(), MOST_LINK_TITLE);
    if (!n.linkTitle().isEmpty() && n.link().isEmpty()) {
      throw new NodeError("There is a link title but no link; nothing was sent");
    }
    Multipart form = Multipart.form().field("token", a.token()).field("user", a.user()).field("message", n.text());
    ObjectNode body = Support.F.objectNode();
    body.put("token", "••••••••").put("user", "••••••••").put("message", n.text());
    put(form, body, "title", n.title());
    put(form, body, "priority", Integer.toString(n.level().pushover));
    put(form, body, "url", n.link());
    put(form, body, "url_title", n.linkTitle());
    put(form, body, "device", a.device() == null ? "" : a.device().strip());
    if (n.level() == Level.URGENT) {
      put(form, body, "retry", Integer.toString(n.retry()));
      put(form, body, "expire", Integer.toString(n.expire()));
    }
    if (n.attachment() != null) {
      long size = n.attachment().size();
      long most = Math.min(MOST_ATTACHMENT, n.largestAttachment());
      String type = n.attachment().contentType();
      if (type != null && !type.isBlank() && !type.toLowerCase(java.util.Locale.ROOT).startsWith("image/")) {
        throw new NodeError("Pushover takes an image as an attachment, and '" + n.attachment().name() + "' is " + type
            + "; nothing was sent");
      }
      if (size <= 0) {
        throw new NodeError("The attachment '" + n.attachment().name() + "' is empty; nothing was sent");
      }
      if (size > most) {
        throw new NodeError("The attachment '" + n.attachment().name() + "' is " + Support.mib(size)
            + ", larger than the " + Support.mib(most) + " Pushover takes (or Largest attachment); nothing was sent");
      }
      form.file("attachment", n.attachment().name(), n.attachment());
      body.put("attachment", n.attachment().name() + " (" + size + " bytes)");
    }
    ObjectNode shown = Support.F.objectNode();
    shown.put("simulated", true).put("service", "pushover").put("method", "POST");
    shown.put("address", a.server() + PATH);
    shown.set("body", body);
    return new Outgoing(KitRequest.post(PATH).body(form), shown, form.length());
  }

  private static void cap(String what, String value, int most) throws NodeError {
    int n = value.codePointCount(0, value.length());
    if (n > most) {
      throw new NodeError(what + " is " + n + " characters; Pushover takes at most " + most + "; nothing was sent");
    }
  }

  private static void put(Multipart form, ObjectNode shown, String name, String value) {
    if (value != null && !value.isEmpty()) {
      form.field(name, value);
      shown.put(name, value);
    }
  }

  @Override
  public ObjectNode result(KitAnswer answer) throws NodeError {
    ObjectNode r = Support.F.objectNode();
    r.put("service", "pushover");
    JsonNode j = Push.read(answer, name());
    if (j != null) {
      r.put("id", j.path("request").asString(""));
      if (j.hasNonNull("receipt")) {
        r.put("receipt", j.path("receipt").asString());
      }
    }
    return r;
  }

  @Override
  public boolean signInRefused(CallFailed f) {
    return f.kind() == CallFailed.Kind.SIGN_IN_REFUSED || Words.pushoverCredentials(f.answer());
  }
}
