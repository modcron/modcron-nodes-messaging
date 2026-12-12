// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.Logger;
import com.modcron.node.Network;
import com.modcron.node.OwnSecrets;
import com.modcron.node.ServiceActionHost;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.SSLContext;

/** A fake engine handle for an account's action: gives the settings and keeps the log. */
final class EmailActionHost implements ServiceActionHost<EmailAccount> {
  final CopyOnWriteArrayList<String> logLines = new CopyOnWriteArrayList<>();
  private final EmailAccount account;
  private final SSLContext trusted;

  EmailActionHost(EmailAccount account, SSLContext trusted) {
    this.account = account;
    this.trusted = trusted;
  }

  @Override
  public String serviceName() {
    return "mail";
  }

  @Override
  public String scope() {
    return "server";
  }

  @Override
  public EmailAccount settings() {
    return account;
  }

  @Override
  public String accessToken() {
    throw new UnsupportedOperationException("not an OAuth service");
  }

  @Override
  public OwnSecrets ownSecrets() {
    throw new UnsupportedOperationException("not used by this action");
  }

  @Override
  public java.net.http.HttpClient.Builder httpClient() {
    var b = java.net.http.HttpClient.newBuilder();
    if (trusted != null) {
      b.sslContext(trusted);
    }
    return b;
  }

  @Override
  public Network network() {
    throw new UnsupportedOperationException("not used by this action");
  }

  @Override
  public Logger log() {
    return new Logger() {
      @Override
      public void debug(String m) {
        logLines.add(m);
      }

      @Override
      public void info(String m) {
        logLines.add(m);
      }

      @Override
      public void warn(String m) {
        logLines.add(m);
      }

      @Override
      public void error(String m, Throwable c) {
        logLines.add(m + (c == null ? "" : " " + c));
      }
    };
  }
}
