// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * A Pushover application and the user it pushes to: the application's API token and the user (or
 * group) key. Push nodes name one; nodes hold no secret.
 */
@ServiceType(
    id = "pushover-account",
    name = "Pushover",
    description =
        "A Pushover application to push through, and the user or group its pushes go to: the"
            + " application's API token and the user key (or a delivery group's key). Create the"
            + " application at pushover.net under Your Applications.",
    icon = "bell")
public record PushoverAccount(
    @Field(
            label = "App token",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The API token of your Pushover application (30 letters and digits). Kept in the"
                    + " server's encrypted secrets file; never shown again, never written to a log line, an error, a"
                    + " simulated result or a Modcron message. A new token is used from the next push on.")
        String appToken,
    @Field(
            label = "User key",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The key of the user (or delivery group) that receives the pushes: 30 letters and"
                    + " digits, shown on the Pushover home page. Kept in the server's encrypted secrets file like the token.")
        String userKey,
    @Field(
            label = "Device",
            help =
                "Optional. The name of one of the user's devices to push to, if not all of them.")
        String device,
    @Field(
            label = "API server",
            help =
                "Leave empty for Pushover (" + PushoverAccount.SERVER + "). Fill it only when calls go"
                    + " through a proxy or a gateway of your own. Put no token in it.")
        String apiServer) {

  /** Pushover's API server. */
  public static final String SERVER = "https://api.pushover.net";

  String server() {
    return apiServer == null || apiServer.isBlank() ? SERVER : apiServer.strip();
  }

  String token() {
    return appToken == null ? "" : appToken.strip();
  }

  String user() {
    return userKey == null ? "" : userKey.strip();
  }

  /** Without the secrets: for anything printed. */
  @Override
  public String toString() {
    return "PushoverAccount[server=" + server() + "]";
  }
}
