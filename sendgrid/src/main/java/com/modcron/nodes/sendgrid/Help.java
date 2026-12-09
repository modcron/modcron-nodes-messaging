// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.sendgrid;

/** Help texts the SendGrid node type and service share. */
final class Help {
  private Help() {}

  static final String ACCOUNT =
      "The SendGrid account to send through. Create a SendGrid account service under Services: it holds"
          + " the API key, the region and a default sender. Nodes hold no secret.";

  static final String NOT_TRIED =
      " Not yet tried against the real SendGrid: its tests run against a stand-in.";
}
