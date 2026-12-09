// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.twilio;

/** Help texts the Twilio node types and service share. */
final class Help {
  private Help() {}

  static final String ACCOUNT =
      "The Twilio account to use. Create a Twilio account service under Services: it holds the Account SID"
          + " and the Auth token (or an API key and its secret). Nodes hold no secret.";

  static final String NOT_TRIED =
      " Not yet tried against the real Twilio: its tests run against a stand-in.";
}
