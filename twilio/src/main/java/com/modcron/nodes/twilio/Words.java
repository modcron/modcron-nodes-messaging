// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Twilio's error answers in plain words. Twilio answers a refusal with {@code {"code": 21211,
 * "message": ..., "more_info": ..., "status": 400}}: each code is named with what it means and what
 * to check.
 */
final class Words {
  private Words() {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What Twilio said of one refusal. */
  record Said(int code, String message, String moreInfo) {}

  /** The code and message of an answer, or null when it is not a Twilio error answer. */
  static Said said(String answer) {
    try {
      JsonNode n = JSON.readTree(answer == null ? "" : answer);
      if (n.path("code").isNumber()) {
        String info = n.path("more_info").asString("").strip();
        return new Said(
            n.path("code").asInt(),
            n.path("message").asString("").strip(),
            info.startsWith("https://www.twilio.com/") ? info : "");
      }
    } catch (RuntimeException notJson) {
      // no code: the kit quotes the start of the answer
    }
    return null;
  }

  /** Each code Twilio Send names: what it means, then what to check. */
  private static final Map<Integer, String> CODES =
      Map.ofEntries(
          Map.entry(20003, "authentication failed: check the Account SID and the Auth token (or the API key and its secret) in the Twilio account service"),
          Map.entry(20404, "not found: check the Account SID in the Twilio account service"),
          Map.entry(21211, "invalid To phone number: it must be in E.164 form, such as +14155550100, and a number Twilio can reach"),
          Map.entry(21212, "invalid From phone number: use a number of this account, in E.164 form"),
          Map.entry(21408, "no permission to send to this region: enable the country in the Twilio Console under Messaging, Geo permissions"),
          Map.entry(21601, "the From number is not an SMS-capable number of this account: check it in the Twilio Console under Phone Numbers"),
          Map.entry(21602, "the Twilio message has no Body: give one"),
          Map.entry(21603, "there is no From: give a From, a Messaging service, or a Default sender in the account service"),
          Map.entry(21604, "there is no To: give a To"),
          Map.entry(21606, "the From number is not a valid, SMS-capable number of this account: check it in the Twilio Console under Phone Numbers"),
          Map.entry(21608, "a trial account can only send to verified numbers: verify the number in the Twilio Console under Verified Caller IDs, or upgrade the account"),
          Map.entry(21609, "the Status callback URL is not valid: it must be a URL Twilio can reach over http or https"),
          Map.entry(21610, "the recipient has unsubscribed (replied STOP) from this sender: Twilio will not send to it until they reply START"),
          Map.entry(21611, "this sender's queue of messages is full: wait, or send more slowly or from another sender"),
          Map.entry(21612, "Twilio cannot route messages from this From to this To (the number is not reachable by SMS from this sender)"),
          Map.entry(21614, "the To number is not a valid mobile number: a landline cannot receive an SMS"),
          Map.entry(21617, "the Body is longer than Twilio takes (1600 characters)"),
          Map.entry(21619, "the Twilio message has no Body and no media: give one of them"),
          Map.entry(21620, "a media URL is not valid: it must be a public http or https address of a file Twilio can fetch"),
          Map.entry(21623, "there are more media URLs than Twilio takes on one message"),
          Map.entry(63003, "Twilio found no WhatsApp account for this To number: check that the number is on WhatsApp"),
          Map.entry(63007, "Twilio found no WhatsApp sender for this From: use a WhatsApp-enabled sender of the account (or the sandbox number), written as whatsapp:+number"),
          Map.entry(63015, "the WhatsApp sandbox can only message numbers that have joined it: the person must send the sandbox's join word first"),
          Map.entry(63016, "WhatsApp only allows a free-form message within 24 hours of the person's last message to you: send an approved template instead"),
          Map.entry(63024, "the WhatsApp recipient is not valid: check the To number"));

  /**
   * What Twilio said, in words, for the kit to use as the error's text; null for the kit's own (429
   * and 5xx, and any answer that is not a Twilio error).
   */
  static String of(int status, String answer) {
    if (status == 429 || status >= 500) {
      return null;
    }
    Said s = said(answer);
    if (s == null) {
      return null;
    }
    String meaning = CODES.get(s.code());
    String twilio = s.message().isEmpty() ? "" : " Twilio said: " + Support.cut(s.message(), 240);
    String more = s.moreInfo().isEmpty() ? "" : " More: " + s.moreInfo();
    if (status == 401 || s.code() == 20003) {
      return "Twilio refused the sign-in (" + status + ", error 20003, " + CODES.get(20003) + ")." + twilio;
    }
    String head = "Twilio refused the request (" + status + ", error " + s.code() + ")";
    if (meaning == null) {
      return head + "." + twilio + more;
    }
    return head + ": " + meaning + "." + twilio + more;
  }

  /** Whether an answer says the account itself was refused (sign-in or Account SID), not one message. */
  static boolean accountRefused(int status, String answer) {
    Said s = said(answer);
    return status == 401 || (s != null && (s.code() == 20003 || s.code() == 20404));
  }
}
