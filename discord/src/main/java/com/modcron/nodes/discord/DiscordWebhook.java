// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeError;
import com.modcron.node.ServiceType;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Discord webhook: the URL Discord gives for a channel (Channel settings, Integrations). The URL
 * holds the webhook's secret token, so the whole URL is a secret.
 */
@ServiceType(
    id = "discord-webhook",
    name = "Discord webhook",
    description =
        "A Discord webhook: a URL that posts to one channel, made in Discord under Channel"
            + " settings, Integrations, Webhooks. Discord nodes set to send by webhook post as"
            + " this webhook (its own name and picture, unless the node gives others). Anyone"
            + " who has the URL can post to the channel, so it is kept as a secret.",
    icon = "brand-discord")
public record DiscordWebhook(
    @Field(
            label = "Webhook URL",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The whole URL Discord shows with Copy Webhook URL, such as"
                    + " https://discord.com/api/webhooks/123456789012345678/abc... It holds the"
                    + " webhook's token, so it is kept in the server's encrypted secrets file; never shown again,"
                    + " never written to a log line, an error or a Modcron message.")
        String url) {

  /** A webhook URL taken apart: where the API is, the webhook's id and its token. */
  record Parsed(String server, String id, String token) {
    /** The path of the webhook under the API server. */
    String path() {
      return "/webhooks/" + id + "/" + token;
    }

    @Override
    public String toString() {
      return "Parsed[webhook " + id + "]";
    }
  }

  private static final Pattern SHAPE =
      Pattern.compile(
          "(https?://[^/?#]+(?:/[^?#]*?)?)/webhooks/([0-9]{5,25})/([A-Za-z0-9_.-]{8,200})/?");

  /**
   * The URL taken apart.
   *
   * @throws NodeError in words (never with the URL) if there is none or it is not a webhook's
   */
  Parsed parse(String service) throws NodeError {
    String u = url == null ? "" : url.strip();
    if (u.isEmpty()) {
      throw new NodeError("The Discord webhook service '" + service + "' has no webhook URL");
    }
    int cut = u.indexOf('?');
    if (cut < 0) {
      cut = u.indexOf('#');
    }
    Matcher m = SHAPE.matcher(cut < 0 ? u : u.substring(0, cut));
    if (!m.matches()) {
      throw new NodeError(
          "The webhook URL of the Discord webhook service '"
              + service
              + "' is not one Discord gives: it should look like"
              + " https://discord.com/api/webhooks/<number>/<token>");
    }
    try {
      URI.create(m.group(1));
    } catch (IllegalArgumentException e) {
      throw new NodeError(
          "The webhook URL of the Discord webhook service '" + service + "' is not a valid address");
    }
    return new Parsed(m.group(1), m.group(2), m.group(3));
  }

  /** Without the URL: for anything printed. */
  @Override
  public String toString() {
    return "DiscordWebhook[]";
  }
}
