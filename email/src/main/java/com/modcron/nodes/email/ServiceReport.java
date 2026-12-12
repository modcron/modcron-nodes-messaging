// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.NodeHost;
import com.modcron.node.ServiceHealth;

/**
 * Says how the Email account service is doing as a whole: the sign-in refused, a server that cannot
 * be reached or whose certificate fails the check is the service's failure; the next good
 * connection clears it. What one call meets (a refused recipient, a full mailbox, a folder that is
 * not there, a connection lost in the middle of a mail) is the message's own error and is never
 * said here. The words are those of {@link MailFailure}, which never hold the password.
 */
final class ServiceReport {
  private ServiceReport() {}

  /** The most characters of the words. */
  static final int MAX_CHARS = 280;

  /** A connection to a server of the account was made and signed in. */
  static void connected(NodeHost<?> host, String service) {
    say(host, service, ServiceHealth.OK, "");
  }

  /** A connection to a server of the account could not be made or signed in. */
  static void connectFailed(NodeHost<?> host, String service, MailFailure f) {
    switch (f.kind()) {
      case SIGN_IN, TLS, OUTAGE -> say(host, service, ServiceHealth.ERROR, cut(f.getMessage()));
      case REFUSED -> {
        // the server answered and refused something of this call: not the service's failure
      }
    }
  }

  /** Tests only: sees each thing said, as {@code service, health, words}, besides the host. */
  static volatile java.util.function.Consumer<String[]> tap;

  private static void say(NodeHost<?> host, String service, ServiceHealth health, String words) {
    if (service == null || service.isBlank()) {
      return;
    }
    java.util.function.Consumer<String[]> seen = tap;
    if (seen != null) {
      seen.accept(new String[] {service.strip(), health.name(), words});
    }
    try {
      host.serviceStatus(service.strip(), health, words);
    } catch (IllegalArgumentException e) {
      // not one of this node's service fields: nothing to say it about
    }
  }

  private static String cut(String words) {
    String one = words == null ? "" : words.replaceAll("\\s+", " ").strip();
    return one.length() <= MAX_CHARS ? one : one.substring(0, MAX_CHARS - 1) + "…";
  }
}
