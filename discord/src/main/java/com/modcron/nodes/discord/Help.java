// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

/** Help texts the Discord node types share. */
final class Help {
  private Help() {}

  static final String NOT_TRIED =
      " Not yet tried against the real Discord: its tests run against a stand-in.";

  static final String NO_GATEWAY =
      " Version 1 does not use Discord's Gateway (the websocket a bot stays connected to): it hears"
          + " no ordinary chat texts, reactions or presence, only interactions (slash commands,"
          + " buttons and menus, forms) that Discord sends to the endpoint.";
}
