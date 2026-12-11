// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.slack;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * A Slack app installed in a workspace: its bot token, its signing secret and the Web API server
 * its calls go to. Every Slack node names one; nodes hold no secret.
 */
@ServiceType(
    id = "slack-bot",
    name = "Slack bot",
    description =
        "A Slack app installed in a Slack workspace. The Slack nodes act as its bot: Slack Send"
            + " posts with its bot token, and Slack In checks that what reaches it was signed by"
            + " Slack with the app's signing secret. Anyone in a channel the bot is in can talk to"
            + " it, so a flow that acts on what it hears should name its channels in Slack In's"
            + " Allowed channels.",
    icon = "brand-slack")
public record SlackBot(
    @Field(
            label = "Bot token",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The app's Bot User OAuth Token (it starts with xoxb-), from the app's page"
                    + " under OAuth & Permissions at api.slack.com/apps. Kept in the server's encrypted"
                    + " secrets file; never shown again, never written to a log line, an error or a"
                    + " Modcron message. The nodes check it when they start (with Slack's"
                    + " auth.test) and write the bot's name and workspace to the node log. A new"
                    + " token (after a reinstall) is used from the next call on, with no reset.")
        String token,
    @Field(
            label = "Signing secret",
            kind = FieldKind.SECRET,
            help =
                "The app's Signing Secret, from its Basic Information page. Only Slack In needs"
                    + " it: it checks the signature on every request and refuses any that Slack"
                    + " did not sign. Leave it empty on a service used only by Slack Send. Kept"
                    + " in the server's encrypted secrets file; never shown again, never written to a log line, an"
                    + " error or a Modcron message.")
        String signingSecret,
    @Field(
            label = "Web API server",
            defaultValue = "\"" + SlackBot.SLACK + "\"",
            help =
                "Where the Web API is: Slack's own, "
                    + SlackBot.SLACK
                    + ", unless calls go through a proxy or a gateway of your own. Put no token"
                    + " in it: it has its own field.")
        String apiServer) {

  /** Slack's own Web API server. */
  public static final String SLACK = "https://slack.com/api";

  /** The Web API server, Slack's own when none is set. */
  public String server() {
    return apiServer == null || apiServer.isBlank() ? SLACK : apiServer.strip();
  }

  /** Without the secrets: for anything printed. */
  @Override
  public String toString() {
    return "SlackBot[apiServer=" + server() + "]";
  }
}
