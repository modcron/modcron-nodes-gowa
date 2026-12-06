// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.nodes.gowa.FakeGowa.Reply;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.FileInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The password never leaks, and the TLS switch. */
class SecretsAndTlsTest extends GowaTestBase {
  static final String B64 =
      Base64.getEncoder().encodeToString((USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));

  @Test
  void thePasswordIsScrubbedFromWhatGowaSaysBack() throws Exception {
    gowa.on(
        "GET",
        "/user/my/privacy",
        Reply.error(401, PASSWORD, "bad credentials " + PASSWORD + " / Basic " + B64));
    String e =
        error(
            new WhatsappUsers(),
            config(WhatsappUsers.Config.class, Map.of("operation", "my-privacy")),
            TestMessage.of("{}"));
    assertThat(e).doesNotContain(PASSWORD).doesNotContain(B64).contains("***");
  }

  @Test
  void noResultOrAttachmentCarriesTheCredentials() throws Exception {
    gowa.on(
        "GET",
        "/app/devices",
        s -> Reply.results("{\"seen\":\"" + s.header("x-device-id") + "\"}"));
    gowa.on("GET", "/statics/a.bin", Reply.bytes("application/octet-stream", new byte[] {1}));
    var request = new GowaRequest();
    Message out =
        run(
            request,
            config(GowaRequest.Config.class, Map.of("path", "/app/devices")),
            TestMessage.of("{}"));
    Message file =
        run(
            request,
            config(
                GowaRequest.Config.class,
                Map.of("path", "/statics/a.bin", "answerAttachment", "a.bin")),
            TestMessage.of("{}"));
    for (Message m : List.of(out, file)) {
      assertThat(m.payload().toString()).doesNotContain(PASSWORD).doesNotContain(B64);
    }
  }

  @Test
  void errorsForEveryNodeKeepThePasswordOut() {
    service = new GowaService("http://127.0.0.1:1/" + PASSWORD, USER, PASSWORD, null, false);
    String e =
        error(
            new WhatsappSend(),
            config(WhatsappSend.Config.class, Map.of("chat", "628")),
            TestMessage.of("{\"text\":\"hi\"}"));
    assertThat(e).doesNotContain(PASSWORD);
  }

  @Test
  void aMultipartBodyIsFinishedOnce() {
    Multipart form = new Multipart().field("a", "1");
    byte[] first = form.body();
    assertThat(form.body()).isSameAs(first);
    assertThat(new String(first, StandardCharsets.UTF_8)).endsWith("--\r\n");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> form.field("b", "2"))
        .isInstanceOf(IllegalStateException.class);
  }

  // ---- TLS

  @TempDir Path dir;

  /** A GOWA answering over HTTPS with a self-signed certificate for another host name. */
  HttpsServer https() throws Exception {
    Path ks = dir.resolve("ks.p12");
    Process p =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "gowa",
                "-keyalg",
                "EC",
                "-dname",
                "CN=elsewhere.example",
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                ks.toString(),
                "-storepass",
                "changeit",
                "-keypass",
                "changeit")
            .redirectErrorStream(true)
            .start();
    assertThat(p.waitFor()).as(new String(p.getInputStream().readAllBytes())).isZero();
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (var in = new FileInputStream(ks.toFile())) {
      store.load(in, "changeit".toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(store, "changeit".toCharArray());
    SSLContext ctx = SSLContext.getInstance("TLS");
    ctx.init(kmf.getKeyManagers(), null, null);
    HttpsServer s = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    s.setHttpsConfigurator(new HttpsConfigurator(ctx));
    s.createContext(
        "/",
        ex -> {
          byte[] b =
              "{\"code\":\"SUCCESS\",\"results\":{\"ok\":1}}".getBytes(StandardCharsets.UTF_8);
          ex.getRequestBody().readAllBytes();
          ex.sendResponseHeaders(200, b.length);
          ex.getResponseBody().write(b);
          ex.close();
        });
    s.start();
    return s;
  }

  @Test
  void aSelfSignedCertificateIsRefusedUnlessChecksAreSkipped() throws Exception {
    HttpsServer s = https();
    try {
      String url = "https://127.0.0.1:" + s.getAddress().getPort();
      var cfg = config(WhatsappUsers.Config.class, Map.of("operation", "my-privacy"));
      service = new GowaService(url, USER, PASSWORD, null, false);
      assertThat(error(new WhatsappUsers(), cfg, TestMessage.of("{}")))
          .startsWith("The TLS connection to GOWA failed")
          .doesNotContain(PASSWORD);
      service = new GowaService(url, USER, PASSWORD, null, true);
      assertThat(result(new WhatsappUsers(), cfg, "{}").path("ok").asInt()).isEqualTo(1);
      service = new GowaService(url, USER, PASSWORD, null, null);
      assertThat(error(new WhatsappUsers(), cfg, TestMessage.of("{}")))
          .startsWith("The TLS connection to GOWA failed");
    } finally {
      s.stop(0);
    }
  }

  static long selectorThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(t -> t.getName().contains("SelectorManager"))
        .count();
  }

  /**
   * The trust-all client must not outlive its call, or it pins the plugin loader.
   * (The proof that a replaced plugin is freed is the analyst's LeakCheck: 0 of 20 loaders kept.)
   */
  @Test
  void theSkipTlsClientLeavesNoThreadBehindItsCall() throws Exception {
    HttpsServer s = https();
    try {
      String url = "https://127.0.0.1:" + s.getAddress().getPort();
      var cfg = config(WhatsappUsers.Config.class, Map.of("operation", "my-privacy"));
      service = new GowaService(url, USER, PASSWORD, null, false);
      error(new WhatsappUsers(), cfg, TestMessage.of("{}")); // the shared checked client exists now
      long before = selectorThreads();
      service = new GowaService(url, USER, PASSWORD, null, true);
      for (int i = 0; i < 10; i++) {
        assertThat(result(new WhatsappUsers(), cfg, "{}").path("ok").asInt()).isEqualTo(1);
      }
      long deadline = System.nanoTime() + 10_000_000_000L;
      while (selectorThreads() > before && System.nanoTime() < deadline) {
        Thread.sleep(50);
      }
      assertThat(selectorThreads()).isLessThanOrEqualTo(before);
    } finally {
      s.stop(0);
    }
  }
}
