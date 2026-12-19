// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.kit.testing.SmallServer;
import com.modcron.node.Field;
import com.modcron.node.Message;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import com.modcron.testing.ServerJvm;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;

/**
 * A limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: nodes that put a file from GOWA on the message as an attachment, each at once, in a real
 * engine with working memory sized as a server sizes it.
 *
 * <ul>
 *   <li>{@code request}: GOWA Request, a GET with "answer as attachment" set;
 *   <li>{@code request-post}: the same with a POST;
 *   <li>{@code media}: WhatsApp Message's download (GOWA's answer names the file, then the file).
 * </ul>
 *
 * The file is {@code mib} MiB (by default the 50 MB a download may be). The stand-in GOWA writes it
 * a chunk at a time, never held whole (it shares the heap), and holds the downloads until all have
 * arrived, so they are read at once.
 *
 * <p>Arguments: {@code <request|request-post|media> <nodes, comma-separated> <expect:
 * file|words|either> [mib]}. Prints what arrived; exits 0 when every node ended in the whole file
 * or a refusal in words, as expected; 1 otherwise. Running out of memory ends the JVM.
 */
public final class DownloadsAtTheLimit {
  private DownloadsAtTheLimit() {}

  /** Sends one message at start. */
  @NodeType(id = "gowa-limit-once", name = "Once", category = "triggers")
  public static class Once implements TriggerNode<Once.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Thread.ofVirtual()
          .start(() -> host.emit("out", host.newMessage(host.json().objectNode().put("go", 1))));
    }
  }

  /** Puts an error's words in the payload, for the sink. */
  @NodeType(id = "gowa-limit-words", name = "Words", category = "general")
  public static class Words implements ProcessNode<Words.Config> {
    public record Config(@Field String note) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      String what = in.error() == null ? "(no error)" : in.error().what();
      return Outputs.to("out", in.withPayload(host.json().objectNode().put("refused", what)));
    }
  }

  static void json(HttpExchange ex, String body) throws IOException {
    byte[] b = body.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(200, b.length);
    ex.getResponseBody().write(b);
    ex.close();
  }

  public static void main(String[] args) throws Exception {
    ServerJvm.requireImageCollector();
    String mode = args[0];
    List<String> nodes = List.of(args[1].split(","));
    String expect = args[2];
    long length = Long.parseLong(args.length > 3 ? args[3] : "50") << 20;
    System.out.println(
        "Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB; " + nodes.size() + " x "
            + mode + " of " + length + " bytes");
    CountDownLatch all = new CountDownLatch(nodes.size());
    HttpServer gowa = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    gowa.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    gowa.createContext(
        "/",
        ex -> {
          ex.getRequestBody().readAllBytes();
          String path = ex.getRequestURI().getPath();
          if (path.startsWith("/message/") && path.endsWith("/download")) {
            String id = path.split("/")[2];
            json(
                ex,
                "{\"code\":\"SUCCESS\",\"message\":\"ok\",\"results\":{\"message_id\":\"" + id
                    + "\",\"media_type\":\"document\",\"filename\":\"" + id + ".bin\","
                    + "\"file_path\":\"statics/media/" + id + ".bin\",\"file_url\":"
                    + "\"http://localhost:3000/statics/media/" + id + ".bin\"}}");
            return;
          }
          // the file: every node reads at once
          all.countDown();
          try {
            all.await(30, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          ex.getResponseHeaders().add("Content-Type", "application/octet-stream");
          ex.sendResponseHeaders(200, length);
          byte[] chunk = new byte[64 * 1024];
          try (OutputStream out = ex.getResponseBody()) {
            for (long sent = 0; sent < length; sent += chunk.length) {
              out.write(chunk, 0, (int) Math.min(chunk.length, length - sent));
            }
          }
        });
    gowa.start();
    boolean ok;
    try (SmallServer server =
        SmallServer.start(
            GowaRequest.class, WhatsappMessage.class, GowaService.class, Once.class, Words.class)) {
      System.out.println("Working memory: " + (server.workBytes() >> 20) + " MB");
      server.service(
          "gowa",
          new GowaService(
              "http://127.0.0.1:" + gowa.getAddress().getPort(), "demo", "demo-password", "",
              false));
      server.node("words", "gowa-limit-words", Map.of());
      server.toSink("words", "out");
      for (String n : nodes) {
        server.node(
            n,
            mode.equals("media") ? "whatsapp-message" : "gowa-request",
            mode.equals("media")
                ? Map.of(
                    "service", "gowa", "operation", "download", "messageId", "3EB0" + n,
                    "chat", "628222@s.whatsapp.net")
                : Map.of(
                    "service", "gowa", "method", mode.equals("request") ? "GET" : "POST",
                    "path", "/files/" + n, "bodyType", "none", "answerAttachment",
                    "file-" + n + ".bin"));
        server.node("once-" + n, "gowa-limit-once", Map.of());
        server.wire("once-" + n, "out", n).toSink(n, "out");
        server.wire(n, "error", "words");
      }
      server.deploy();
      boolean arrived = server.awaitArrived(nodes.size(), Duration.ofSeconds(180));
      int results = 0;
      int words = 0;
      for (SmallServer.Arrived a : server.arrived()) {
        JsonNode p = a.payload();
        if (p.has("refused")) {
          System.out.println("Refused in words: " + p.path("refused").asString());
          words++;
        } else {
          System.out.println("A result: attachments " + a.attachments());
          if (a.attachments().size() == 1 && a.attachments().values().iterator().next() == length) {
            results++;
          } else {
            System.out.println("... not the whole of what was sent (" + length + " bytes)");
          }
        }
      }
      ok = arrived && results + words == nodes.size();
      if (expect.equals("file")) {
        ok &= results == nodes.size();
      } else if (expect.equals("words")) {
        ok &= words == nodes.size();
      }
      System.out.println(
          (ok ? "OK" : "NOT OK") + ": " + results + " whole, " + words + " in words, of "
              + nodes.size() + (arrived ? "" : " (not all arrived in time)"));
    } finally {
      gowa.stop(0);
    }
    System.exit(ok ? 0 : 1);
  }
}
