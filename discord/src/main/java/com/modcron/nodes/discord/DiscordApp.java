// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.discord;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeError;
import com.modcron.node.ServiceType;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * A Discord application: its public key, which Discord In checks every request against, and the
 * API server answers to its interactions are sent through.
 */
@ServiceType(
    id = "discord-app",
    name = "Discord application",
    description =
        "A Discord application, made in the Discord Developer Portal. Discord In checks that"
            + " what reaches it was signed by Discord with this application's public key, and"
            + " Discord nodes set to answer an interaction send through it.",
    icon = "brand-discord")
public record DiscordApp(
    @Field(
            label = "Public key",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The application's public key from General Information in the Developer Portal:"
                    + " 64 letters and digits (0-9, a-f). Discord In answers only requests signed"
                    + " with it. Kept in the server's encrypted secrets file like any other value"
                    + " here.")
        String publicKey,
    @Field(
            label = "Application ID",
            help =
                "The application's ID from General Information (a long number). Optional: an"
                    + " answer to an interaction uses the one in the interaction itself unless"
                    + " this is set.")
        String applicationId,
    @Field(
            label = "API server",
            defaultValue = "\"" + DiscordBot.DISCORD + "\"",
            help =
                "Where Discord's API is: " + DiscordBot.DISCORD + " unless you reach it by"
                    + " another address. Used to answer interactions.")
        String apiServer) {

  private static final Pattern HEX64 = Pattern.compile("[0-9a-fA-F]{64}");

  /** The API server, Discord's own when none is set. */
  public String server() {
    return apiServer == null || apiServer.isBlank() ? DiscordBot.DISCORD : apiServer.strip();
  }

  /**
   * The public key's 32 bytes.
   *
   * @throws NodeError in words (never with the key) if there is none or it is not one
   */
  byte[] key(String service) throws NodeError {
    String k = publicKey == null ? "" : publicKey.strip();
    if (k.isEmpty()) {
      throw new NodeError("The Discord application service '" + service + "' has no public key");
    }
    if (!HEX64.matcher(k).matches()) {
      throw new NodeError(
          "The public key of the Discord application service '"
              + service
              + "' is not one Discord gives: it is 64 letters and digits, 0-9 and a-f (copy it"
              + " from General Information in the Developer Portal)");
    }
    return HexFormat.of().parseHex(k);
  }

  /** Without the key: for anything printed. */
  @Override
  public String toString() {
    return "DiscordApp[apiServer=" + server() + "]";
  }
}
