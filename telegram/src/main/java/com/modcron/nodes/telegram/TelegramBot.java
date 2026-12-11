// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * A Telegram bot: its token from @BotFather, and the Bot API server it is reached through. Every
 * Telegram node names one; nodes hold no token.
 */
@ServiceType(
    id = "telegram-bot",
    name = "Telegram bot",
    description =
        "A Telegram bot, made with @BotFather in Telegram. The Telegram nodes act as this bot: they"
            + " read what people send it and send as it. Anyone can find and message a bot, so a"
            + " flow that acts on what it is sent should name its chats in Telegram In's Allowed"
            + " chats.",
    icon = "brand-telegram")
public record TelegramBot(
    @Field(
            label = "Bot token",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The token @BotFather gave when the bot was made, such as 123456789:AAF... Kept"
                    + " in the server's encrypted secrets file; never shown again, never written to a log line, an"
                    + " error or a Modcron message. The nodes check it when they start (with"
                    + " Telegram's getMe) and write the bot's @username to the node log. A new"
                    + " token (after /revoke) is used from the next poll or message on, with no"
                    + " reset; another bot's token makes Telegram In read that bot's updates from"
                    + " the start.")
        String token,
    @Field(
            label = "Bot API server",
            defaultValue = "\"" + TelegramBot.TELEGRAM + "\"",
            help =
                "Where the Bot API is: Telegram's own, " + TelegramBot.TELEGRAM + ", unless you run"
                    + " a Bot API server of your own (telegram-bot-api). Put no token in it: it"
                    + " has its own field.")
        String apiServer) {

  /** Telegram's own Bot API server. */
  public static final String TELEGRAM = "https://api.telegram.org";

  /** The Bot API server, Telegram's own when none is set. */
  public String server() {
    return apiServer == null || apiServer.isBlank() ? TELEGRAM : apiServer.strip();
  }

  /** Without the token: for anything printed. */
  @Override
  public String toString() {
    return "TelegramBot[apiServer=" + server() + "]";
  }
}
