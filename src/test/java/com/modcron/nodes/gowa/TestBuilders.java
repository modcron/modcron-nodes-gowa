// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.TlsTrust;
import java.net.Socket;
import java.net.http.HttpClient;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * What the host gives a plugin for its HTTP client, as a test needs it: the JDK's defaults, and for
 * {@link TlsTrust#UNVERIFIED} a context that accepts any certificate (the engine's own does that
 * for a node whose type says it skips the checks).
 */
final class TestBuilders implements GowaClient.Builders {
  static final TestBuilders INSTANCE = new TestBuilders();

  @Override
  public HttpClient.Builder of(TlsTrust trust) {
    HttpClient.Builder b = HttpClient.newBuilder();
    if (trust == TlsTrust.UNVERIFIED) b.sslContext(trustAll());
    return b;
  }

  static SSLContext trustAll() {
    TrustManager tm =
        new X509ExtendedTrustManager() {
          public void checkClientTrusted(X509Certificate[] c, String a) {}

          public void checkServerTrusted(X509Certificate[] c, String a) {}

          public void checkClientTrusted(X509Certificate[] c, String a, Socket s) {}

          public void checkServerTrusted(X509Certificate[] c, String a, Socket s) {}

          public void checkClientTrusted(X509Certificate[] c, String a, SSLEngine e) {}

          public void checkServerTrusted(X509Certificate[] c, String a, SSLEngine e) {}

          public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
          }
        };
    try {
      SSLContext ctx = SSLContext.getInstance("TLS");
      ctx.init(null, new TrustManager[] {tm}, new SecureRandom());
      return ctx;
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
