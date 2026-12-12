// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.email;

import com.modcron.node.Logger;
import com.modcron.node.Network;
import com.modcron.node.NodeError;
import com.modcron.node.OwnSecrets;
import com.modcron.node.ServiceActionHost;
import com.modcron.node.TlsTrust;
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
  public java.net.http.HttpClient.Builder httpClient(TlsTrust trust) {
    return httpClient();
  }

  @Override
  public javax.net.ssl.SSLSocketFactory tlsSocketFactory(TlsTrust trust) throws NodeError {
    if (trust == TlsTrust.VERIFIED) {
      return (trusted != null ? trusted : defaultContext()).getSocketFactory();
    }
    if (!account.checksCertificates()) {
      try {
        SSLContext all = SSLContext.getInstance("TLS");
        all.init(null, new javax.net.ssl.TrustManager[] {trustAll()}, null);
        return all.getSocketFactory();
      } catch (java.security.GeneralSecurityException e) {
        throw new NodeError("no TLS");
      }
    }
    throw new NodeError("This service does not skip TLS checks");
  }

  private static SSLContext defaultContext() throws NodeError {
    try {
      return SSLContext.getDefault();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new NodeError("no TLS");
    }
  }

  private static javax.net.ssl.X509TrustManager trustAll() {
    return new javax.net.ssl.X509TrustManager() {
      public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}

      public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}

      public java.security.cert.X509Certificate[] getAcceptedIssuers() {
        return new java.security.cert.X509Certificate[0];
      }
    };
  }

  @Override
  public javax.net.ssl.X509TrustManager trustManager(TlsTrust trust) {
    throw new UnsupportedOperationException("not used by this action");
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
