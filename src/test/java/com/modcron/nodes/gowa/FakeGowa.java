// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A fake GOWA server on a local port. It never contacts a real one, nor WhatsApp. Routes are tried
 * in the order they were added; an unknown route answers 404 in GOWA's envelope.
 */
final class FakeGowa implements AutoCloseable {
  static final JsonMapper J = JsonMapper.builder().build();

  /** One part of a multipart body. */
  record Part(String name, String filename, String contentType, byte[] data) {
    String text() {
      return new String(data, StandardCharsets.UTF_8);
    }
  }

  /** What the fake saw. */
  record Seen(
      String method, String path, String query, Map<String, String> headers, byte[] bodyBytes) {
    JsonNode body() {
      return bodyBytes.length == 0 ? null : J.readTree(bodyBytes);
    }

    String header(String name) {
      return headers.get(name.toLowerCase());
    }

    /** The query as decoded name/value pairs. */
    Map<String, String> params() {
      Map<String, String> m = new LinkedHashMap<>();
      if (query != null) {
        for (String p : query.split("&")) {
          String[] kv = p.split("=", 2);
          m.put(
              java.net.URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
              kv.length > 1 ? java.net.URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
      }
      return m;
    }

    /** The parts of a multipart/form-data body, in order. */
    List<Part> parts() {
      String ct = header("content-type");
      if (ct == null || !ct.startsWith("multipart/form-data; boundary=")) {
        throw new AssertionError("Not multipart: " + ct);
      }
      byte[] delimiter =
          ("--" + ct.substring(ct.indexOf('=') + 1)).getBytes(StandardCharsets.ISO_8859_1);
      List<Part> parts = new ArrayList<>();
      int at = indexOf(bodyBytes, delimiter, 0);
      while (at >= 0) {
        int start = at + delimiter.length;
        if (bodyBytes[start] == '-' && bodyBytes[start + 1] == '-') {
          break;
        }
        start += 2; // CRLF
        int next = indexOf(bodyBytes, delimiter, start);
        byte[] part = Arrays.copyOfRange(bodyBytes, start, next - 2); // drop CRLF before delimiter
        int split = indexOf(part, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), 0);
        String head = new String(part, 0, split, StandardCharsets.UTF_8);
        byte[] data = Arrays.copyOfRange(part, split + 4, part.length);
        String name = attr(head, "name");
        String filename = attr(head, "filename");
        String type = null;
        for (String line : head.split("\r\n")) {
          if (line.toLowerCase().startsWith("content-type:")) {
            type = line.substring(13).strip();
          }
        }
        parts.add(new Part(name, filename, type, data));
        at = next;
      }
      return parts;
    }

    /** The text fields of a multipart body; a repeated name keeps its last value. */
    Map<String, String> fields() {
      Map<String, String> m = new LinkedHashMap<>();
      for (Part p : parts()) {
        if (p.filename() == null) {
          m.put(p.name(), p.text());
        }
      }
      return m;
    }

    Part file(String name) {
      return parts().stream()
          .filter(p -> p.name().equals(name) && p.filename() != null)
          .findFirst()
          .orElse(null);
    }

    private static String attr(String head, String name) {
      var m = Pattern.compile("[; ]" + name + "=\"([^\"]*)\"").matcher(head);
      return m.find() ? m.group(1) : null;
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
      outer:
      for (int i = from; i <= hay.length - needle.length; i++) {
        for (int j = 0; j < needle.length; j++) {
          if (hay[i + j] != needle[j]) {
            continue outer;
          }
        }
        return i;
      }
      return -1;
    }
  }

  /** What to answer. */
  record Reply(int status, byte[] body, Map<String, String> headers) {
    static Reply json(int status, String json) {
      return new Reply(
          status,
          json.getBytes(StandardCharsets.UTF_8),
          Map.of("Content-Type", "application/json"));
    }

    /** GOWA's success envelope around the given results JSON. */
    static Reply results(String resultsJson) {
      return json(
          200, "{\"code\":\"SUCCESS\",\"message\":\"Success\",\"results\":" + resultsJson + "}");
    }

    static Reply bytes(String contentType, byte[] data) {
      return new Reply(200, data, Map.of("Content-Type", contentType));
    }

    static Reply error(int status, String code, String message) {
      return json(status, "{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    Reply with(String header, String value) {
      Map<String, String> h = new LinkedHashMap<>(headers);
      h.put(header, value);
      return new Reply(status, body, h);
    }
  }

  private record Route(String method, Pattern path, Function<Seen, Reply> handler) {}

  final HttpServer server;
  final List<Seen> seen = new CopyOnWriteArrayList<>();
  private final List<Route> routes = new ArrayList<>();

  FakeGowa() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          Map<String, String> headers = new LinkedHashMap<>();
          ex.getRequestHeaders()
              .forEach((k, v) -> headers.put(k.toLowerCase(), String.join(",", v)));
          Seen s =
              new Seen(
                  ex.getRequestMethod(),
                  ex.getRequestURI().getRawPath(),
                  ex.getRequestURI().getRawQuery(),
                  headers,
                  ex.getRequestBody().readAllBytes());
          seen.add(s);
          Reply r = Reply.error(404, "NOT_FOUND", "no route for " + s.method() + " " + s.path());
          synchronized (routes) {
            for (Route route : routes) {
              if (route.method().equals(s.method()) && route.path().matcher(s.path()).matches()) {
                r = route.handler().apply(s);
                break;
              }
            }
          }
          r.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
          ex.sendResponseHeaders(r.status(), r.body().length == 0 ? -1 : r.body().length);
          if (r.body().length > 0) {
            ex.getResponseBody().write(r.body());
          }
          ex.close();
        });
    server.start();
  }

  String base() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Answers requests whose method matches and whose raw path matches the regex. */
  FakeGowa on(String method, String pathRegex, Function<Seen, Reply> handler) {
    synchronized (routes) {
      routes.add(new Route(method, Pattern.compile(pathRegex), handler));
    }
    return this;
  }

  FakeGowa on(String method, String pathRegex, Reply reply) {
    return on(method, pathRegex, s -> reply);
  }

  /** Answers every request with GOWA's success envelope and the given results. */
  FakeGowa any(String resultsJson) {
    for (String m : List.of("GET", "POST", "PUT", "PATCH", "DELETE")) {
      on(m, ".*", Reply.results(resultsJson));
    }
    return this;
  }

  Seen last() {
    return seen.getLast();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
