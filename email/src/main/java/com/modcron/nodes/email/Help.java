// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

/** Help texts the Email node types share. */
final class Help {
  private Help() {}

  static final String ACCOUNT =
      "The email account to use. Create an Email account service under Services: it holds the"
          + " servers, the user and the password. Nodes hold no password.";

  static final String NOT_TRIED =
      " Not yet tried against a real mail provider: its tests run against a local test mail"
          + " server.";
}
