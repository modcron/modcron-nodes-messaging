// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;

/**
 * The local test mail server (SMTP and IMAP on loopback) in a JVM of its own, for the jar tests,
 * whose own class path has no mail library: so the plugin can only be using the ones it carries.
 * Args: the SMTP port, the IMAP port, the user, the password. Prints "ready" and runs until its
 * standard input closes.
 */
public final class MailServerProcess {
  public static void main(String[] args) throws Exception {
    GreenMail gm =
        new GreenMail(
            new ServerSetup[] {
              new ServerSetup(Integer.parseInt(args[0]), "127.0.0.1", ServerSetup.PROTOCOL_SMTP),
              new ServerSetup(Integer.parseInt(args[1]), "127.0.0.1", ServerSetup.PROTOCOL_IMAP)
            });
    gm.start();
    gm.setUser(args[2], args[2], args[3]);
    System.out.println("ready");
    System.out.flush();
    while (System.in.read() >= 0) {
      // until the test ends
    }
    gm.stop();
  }
}
