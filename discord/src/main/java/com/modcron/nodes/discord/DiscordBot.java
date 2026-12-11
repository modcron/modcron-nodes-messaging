// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeError;
import com.modcron.node.ServiceType;

/** A Discord bot: its token from the Developer Portal, and the API server it is reached through. */
@ServiceType(
    id = "discord-bot",
    name = "Discord bot",
    description =
        "A Discord bot, made in the Discord Developer Portal (Applications, Bot). Discord nodes"
            + " set to send by bot act as this bot in the channels it can see. The bot must have"
            + " been added to the server, with the right to send messages in the channel.",
    icon = "brand-discord")
public record DiscordBot(
    @Field(
            label = "Bot token",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The bot's token from the Developer Portal (Bot, Reset Token). Kept in the"
                    + " server's encrypted secrets file; never shown again, never written to a log line, an error"
                    + " or a Modcron message. A new token is used from the next send on, with no"
                    + " reset.")
        String token,
    @Field(
            label = "API server",
            defaultValue = "\"" + DiscordBot.DISCORD + "\"",
            help =
                "Where Discord's API is: " + DiscordBot.DISCORD + " unless you reach it by"
                    + " another address. Put no token in it: it has its own field.")
        String apiServer) {

  /** Discord's own API server, at the version this plugin was written for. */
  public static final String DISCORD = "https://discord.com/api/v10";

  /** The API server, Discord's own when none is set. */
  public String server() {
    return apiServer == null || apiServer.isBlank() ? DISCORD : apiServer.strip();
  }

  /** The token, trimmed, without a pasted "Bot " in front. */
  String key() throws NodeError {
    String t = token == null ? "" : token.strip();
    if (t.regionMatches(true, 0, "Bot ", 0, 4)) {
      t = t.substring(4).strip();
    }
    if (t.isEmpty()) {
      throw new NodeError("The Discord bot service has no bot token");
    }
    if (t.chars().anyMatch(c -> c <= ' ' || c > '~')) {
      throw new NodeError(
          "The bot token of the Discord bot service has a space or another character a token"
              + " never has (was something else pasted with it?)");
    }
    return t;
  }

  /** Without the token: for anything printed. */
  @Override
  public String toString() {
    return "DiscordBot[apiServer=" + server() + "]";
  }
}
