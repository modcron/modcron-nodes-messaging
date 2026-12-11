// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/** A Gotify server and an application's token: Gotify pushes belong to an application. */
@ServiceType(
    id = "gotify-server",
    name = "Gotify",
    description =
        "A Gotify server of your own and the token of an application on it. Create the application"
            + " in Gotify's web page under Apps: its token is what pushes are sent with (a client"
            + " token cannot push).",
    icon = "bell")
public record GotifyServer(
    @Field(
            label = "Server",
            required = true,
            help =
                "The address of the Gotify server, such as https://gotify.example.com (a path is allowed"
                    + " when it sits behind a proxy).")
        String serverUrl,
    @Field(
            label = "App token",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The token of a Gotify application (not a client token). Kept in the server's encrypted secrets file;"
                    + " never shown again, never written to a log line, an error, a simulated result or a"
                    + " Modcron message.")
        String appToken) {

  String server() {
    return serverUrl == null ? "" : serverUrl.strip();
  }

  String token() {
    return appToken == null ? "" : appToken.strip();
  }

  /** Without the token: for anything printed. */
  @Override
  public String toString() {
    return "GotifyServer[server=" + server() + "]";
  }
}
