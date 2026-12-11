// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeError;
import com.modcron.node.ServiceType;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * A Twilio account as a node uses it: the Account SID, the Auth token or an API key with its secret,
 * and a default sender. Every Twilio node names one; nodes hold no secret.
 */
@ServiceType(
    id = "twilio-account",
    name = "Twilio account",
    description =
        "A Twilio account to send Twilio messages through and to check webhooks against: its Account SID, and"
            + " its Auth token or an API key with its secret (both are kept in the server's encrypted secrets file). Twilio"
            + " Send signs in with the API key when one is given, else with the Auth token. Twilio Check"
            + " Signature needs the Auth token: Twilio signs its webhooks with it, and an API key's secret"
            + " cannot check them.",
    icon = "message-circle")
public record TwilioAccount(
    @Field(
            label = "Account SID",
            required = true,
            help =
                "The account's SID from the Twilio Console: AC followed by 32 letters or digits. Not a"
                    + " secret, but it names the account in every call.")
        String accountSid,
    @Field(
            label = "Auth token",
            kind = FieldKind.SECRET,
            help =
                "The account's Auth token from the Twilio Console. It signs in Twilio Send (when no API key"
                    + " is given) and it is what Twilio Check Signature checks webhooks with. Kept in the"
                    + " server's encrypted secrets file; never shown again, never written to a log line, an error, a"
                    + " simulated result or a Modcron message. A new token is used from the next call on,"
                    + " with no reset.")
        String authToken,
    @Field(
            label = "API key SID",
            help =
                "Optional. An API key's SID (SK followed by 32 letters or digits), to sign in Twilio Send"
                    + " with a key instead of the Auth token. A key can be revoked alone. Needs the API key"
                    + " secret as well.")
        String apiKeySid,
    @Field(
            label = "API key secret",
            kind = FieldKind.SECRET,
            help =
                "The secret Twilio showed once when it made the API key. Kept in the server's encrypted secrets file, never"
                    + " shown again. It cannot check webhooks: that needs the Auth token.")
        String apiKeySecret,
    @Field(
            label = "Default sender",
            help =
                "Optional. The number or sender Twilio Send uses when a node gives no From and no"
                    + " Messaging service, such as +15005550006. It must be a number of the account.")
        String defaultFrom,
    @Field(
            label = "API server",
            help =
                "Leave empty for https://api.twilio.com. Fill it only for a Twilio region's address"
                    + " (such as https://api.dublin.ie1.twilio.com; the account must be set up for the"
                    + " region) or a proxy or gateway of your own. Put no key in it.")
        String apiServer) {

  /** Twilio's API server. */
  public static final String SERVER = "https://api.twilio.com";

  static final Pattern ACCOUNT_SID = Pattern.compile("AC[0-9a-fA-F]{32}");
  static final Pattern KEY_SID = Pattern.compile("SK[0-9a-fA-F]{32}");

  /** The API server: the one given, else Twilio's. */
  public String server() {
    return apiServer != null && !apiServer.isBlank() ? apiServer.strip() : SERVER;
  }

  String sid() {
    return accountSid == null ? "" : accountSid.strip();
  }

  /** The Auth token without surrounding blanks, or "". */
  String token() {
    return authToken == null ? "" : authToken.strip();
  }

  String keySid() {
    return apiKeySid == null ? "" : apiKeySid.strip();
  }

  String keySecret() {
    return apiKeySecret == null ? "" : apiKeySecret.strip();
  }

  /** Whether sending signs in with an API key (a key SID or secret is given), else with the token. */
  boolean usesKey() {
    return !keySid().isEmpty() || !keySecret().isEmpty();
  }

  /** The user and password Twilio Send signs in with. */
  String[] login(String service) throws NodeError {
    String sid = sid();
    if (sid.isEmpty()) {
      throw new NodeError("The Twilio account service '" + service + "' has no Account SID");
    }
    if (!ACCOUNT_SID.matcher(sid).matches()) {
      throw new NodeError(
          "The Account SID of the Twilio account service '"
              + service
              + "' is not one Twilio gives (AC followed by 32 letters or digits): copy it from the Twilio Console");
    }
    if (usesKey()) {
      if (keySid().isEmpty() || keySecret().isEmpty()) {
        throw new NodeError(
            "The Twilio account service '" + service + "' has " + (keySid().isEmpty() ? "an API key secret but no API key SID" : "an API key SID but no API key secret")
                + ": give both, or neither to sign in with the Auth token");
      }
      if (!KEY_SID.matcher(keySid()).matches()) {
        throw new NodeError(
            "The API key SID of the Twilio account service '"
                + service
                + "' is not one Twilio gives (SK followed by 32 letters or digits)");
      }
      return new String[] {keySid(), keySecret()};
    }
    if (token().isEmpty()) {
      throw new NodeError(
          "The Twilio account service '" + service + "' has no Auth token and no API key: give one of them");
    }
    return new String[] {sid, token()};
  }

  /** The value of the Authorization header for a login. */
  static String basic(String[] login) {
    return "Basic " + Base64.getEncoder().encodeToString((login[0] + ":" + login[1]).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  /** Without the secrets: for anything printed. */
  @Override
  public String toString() {
    return "TwilioAccount[server=" + server() + ", sid=" + sid() + "]";
  }
}
