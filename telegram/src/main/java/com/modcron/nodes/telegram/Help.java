// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.telegram;

/** Help texts the Telegram node types share. */
final class Help {
  private Help() {}

  static final String BOT =
      "The Telegram bot to act as. Create a Telegram bot service under Services: it holds the bot"
          + " token from @BotFather. Nodes hold no token.";

  static final String NOT_TRIED =
      " Not yet tried against the real Telegram: its tests run against a stand-in.";
}
