// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.push;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/** An ntfy server and the topic pushes go to, with the sign-in the topic needs, if any. */
@ServiceType(
    id = "ntfy-server",
    name = "ntfy",
    description =
        "An ntfy server (ntfy.sh or one of your own) and the topic to publish to, with an access"
            + " token or a user and password when the topic is protected. Anyone who knows an open"
            + " topic's name can read it: give a topic of your own a name that is hard to guess, or"
            + " protect it.",
    icon = "bell")
public record NtfyServer(
    @Field(
            label = "Server",
            required = true,
            defaultValue = "\"" + NtfyServer.PUBLIC + "\"",
            help =
                "The address of the ntfy server, such as " + NtfyServer.PUBLIC + " or"
                    + " https://ntfy.example.com (a path is allowed when it sits behind a proxy). Put no"
                    + " user or password in it: they have their own fields.")
        String serverUrl,
    @Field(
            label = "Topic",
            required = true,
            help = "The topic to publish to: letters, digits, _ and - only, at most 64 characters.")
        String topic,
    @Field(
            label = "Access token",
            kind = FieldKind.SECRET,
            help =
                "Optional. An ntfy access token (it starts with tk_) when the topic needs sign-in. Use this"
                    + " or a user and password, not both. Kept in the server's encrypted secrets file; never shown again,"
                    + " never written to a log line, an error, a simulated result or a Modcron message.")
        String accessToken,
    @Field(label = "User", help = "Optional. A user name for a topic that needs sign-in; with Password.")
        String username,
    @Field(
            label = "Password",
            kind = FieldKind.SECRET,
            help = "Optional. The user's password. Kept in the server's encrypted secrets file like the token.")
        String password) {

  /** The public ntfy server. */
  public static final String PUBLIC = "https://ntfy.sh";

  String server() {
    return serverUrl == null ? "" : serverUrl.strip();
  }

  String token() {
    return accessToken == null ? "" : accessToken.strip();
  }

  /** Without the secrets: for anything printed. */
  @Override
  public String toString() {
    return "NtfyServer[server=" + server() + ", topic=" + (topic == null ? "" : topic.strip()) + "]";
  }
}
