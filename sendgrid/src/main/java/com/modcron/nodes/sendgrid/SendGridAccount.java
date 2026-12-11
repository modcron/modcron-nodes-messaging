// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * A SendGrid account as a node uses it: an API key, the region its data lives in, and a default
 * sender. Every SendGrid node names one; nodes hold no secret.
 */
@ServiceType(
    id = "sendgrid-account",
    name = "SendGrid account",
    description =
        "A SendGrid account to send email through: its API key (with the Mail Send permission), its"
            + " region (global, or the EU region for an account whose data lives in the EU) and the"
            + " address emails come from unless a node says otherwise. SendGrid only sends from an"
            + " address or domain verified in the account (Sender Authentication).",
    icon = "mail-forward")
public record SendGridAccount(
    @Field(
            label = "API key",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "An API key from SendGrid (Settings, API Keys). It starts with SG. and needs at least"
                    + " the Mail Send permission. Kept in the server's encrypted secrets file; never shown again, never"
                    + " written to a log line, an error, a simulated result or a Modcron message. A new"
                    + " key is used from the next email on, with no reset.")
        String apiKey,
    @Field(
            label = "Region",
            kind = FieldKind.SELECT,
            options = {SendGridAccount.GLOBAL, SendGridAccount.EU},
            defaultValue = "\"" + SendGridAccount.GLOBAL + "\"",
            help =
                "Where the account's data lives: global (" + SendGridAccount.GLOBAL_SERVER + ") or EU ("
                    + SendGridAccount.EU_SERVER + "). A key only works in the region of its account:"
                    + " a key of an EU account is refused (401) by the global server, and the other"
                    + " way round.")
        String region,
    @Field(
            label = "Default sender",
            help =
                "The address emails come from when a node gives no From, such as"
                    + " notices@example.com. It must be a sender or on a domain verified in SendGrid.")
        String fromAddress,
    @Field(
            label = "Default sender name",
            help = "Optional. The name shown with the default sender, such as Example Notices.")
        String fromName,
    @Field(
            label = "API server",
            help =
                "Leave empty: the region says where the API is. Fill it only when calls go through a"
                    + " proxy or a gateway of your own; it then replaces the region's address. Put no"
                    + " key in it: it has its own field.")
        String apiServer) {

  static final String GLOBAL = "global";
  static final String EU = "EU";

  /** SendGrid's global API server. */
  public static final String GLOBAL_SERVER = "https://api.sendgrid.com";

  /** SendGrid's EU API server. */
  public static final String EU_SERVER = "https://api.eu.sendgrid.com";

  /** The API server: the one given, else the region's. */
  public String server() {
    if (apiServer != null && !apiServer.isBlank()) {
      return apiServer.strip();
    }
    return EU.equalsIgnoreCase(region == null ? "" : region.strip()) ? EU_SERVER : GLOBAL_SERVER;
  }

  /** The API key without surrounding blanks, or "". */
  String key() {
    return apiKey == null ? "" : apiKey.strip();
  }

  /** Without the key: for anything printed. */
  @Override
  public String toString() {
    return "SendGridAccount[server=" + server() + ", sender=" + (fromAddress == null ? "" : fromAddress) + "]";
  }
}
