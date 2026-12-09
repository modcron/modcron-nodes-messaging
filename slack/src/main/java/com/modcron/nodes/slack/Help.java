// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

/** Help texts the Slack node types share. */
final class Help {
  private Help() {}

  static final String BOT =
      "The Slack bot to act as. Create a Slack bot service under Services: it holds the app's bot"
          + " token and signing secret. Nodes hold no secret.";

  static final String NOT_TRIED =
      " Not yet tried against the real Slack: its tests run against a stand-in.";
}
