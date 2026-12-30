// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.NodeError;
import com.modcron.node.TlsTrust;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Calls a GOWA server's REST API with the JDK HTTP client: Basic auth from the service, the device
 * as {@code X-Device-Id}, JSON or multipart bodies. GOWA answers with an envelope {@code {status?,
 * code, message, results}}; {@link #results} returns its {@code results}. A call that was throttled
 * (429) or met a briefly unavailable server (502, 503, 504) is repeated after the time GOWA asks
 * for (Retry-After) or 1, 2, 4 ... seconds, at most 60 seconds a wait and five tries in all. Error
 * answers become {@link GowaException}. The password is never written to an error: addresses and
 * headers are left out of error texts, and anything GOWA says back is scrubbed of it.
 */
final class GowaClient {
  static final JsonMapper JSON = Json.MAPPER;

  /** The most bytes of a JSON answer that are read. */
  static final long MAX_ANSWER_BYTES = 10L * 1024 * 1024;

  /** The most bytes of a media file that are read. */
  static final long MAX_DOWNLOAD_BYTES = 50L * 1024 * 1024;

  /** The most seconds one wait for a throttled call may take. */
  static final int MAX_WAIT_SECONDS = 60;

  /** Tries in all, the first included. */
  static final int MAX_TRIES = 5;

  /** How the client waits between tries; replaced in tests. */
  interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  /** A raw answer: status, headers (names in lower case) and body. */
  record Raw(int status, Map<String, String> headers, byte[] body) {
    JsonNode json() {
      if (body.length == 0) {
        return JSON.createObjectNode();
      }
      return JSON.readTree(body);
    }

    String contentType() {
      return headers.getOrDefault("content-type", "application/octet-stream");
    }
  }

  /**
   * The work of every client runs on virtual threads (the JDK default is a cached pool of platform
   * threads). Shared and never shut down: closing a client leaves the executor it was given alone.
   */
  private static final java.util.concurrent.ExecutorService EXECUTOR =
      java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();

  /**
   * Where a client's builder comes from: the host's ({@code host.httpClient(trust)}), so a call
   * goes through the server's outbound proxy and trusts the certificates the server is given.
   */
  interface Builders {
    HttpClient.Builder of(TlsTrust trust) throws NodeError;
  }

  /**
   * The one client that checks certificates, shared by this plugin load (never a JDK-wide one: a
   * replaced plugin takes it with its class loader). Made from the first host's builder; a server
   * has one engine and so one outbound proxy.
   */
  private static HttpClient checked; // guarded by GowaClient.class

  private static synchronized HttpClient checked(HttpClient.Builder fromHost) {
    if (checked == null) {
      // no plugin class loader in the context of the selector thread it starts
      Thread me = Thread.currentThread();
      ClassLoader before = me.getContextClassLoader();
      me.setContextClassLoader(ClassLoader.getPlatformClassLoader());
      try {
        checked = build(fromHost);
      } finally {
        me.setContextClassLoader(before);
      }
    }
    return checked;
  }

  /** For tests: start afresh, so the next client is made from the next host's builder. */
  static synchronized void resetChecked() {
    if (checked != null) {
      checked.shutdownNow();
      checked = null;
    }
  }

  private static HttpClient build(HttpClient.Builder fromHost) {
    return fromHost
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(10))
        .executor(EXECUTOR)
        .build();
  }

  private final Builders builders;
  private final String base;
  private final String origin;
  private final String authorization;
  private final String password;
  private final String device;
  private final boolean skipTlsChecks;
  private final Duration timeout;
  private final Sleeper sleeper;

  GowaClient(
      Builders builders,
      String base,
      String username,
      String password,
      String device,
      boolean skipTlsChecks,
      Duration timeout,
      Sleeper sleeper)
      throws NodeError {
    this.builders = builders;
    String b = base.strip();
    while (b.endsWith("/")) {
      b = b.substring(0, b.length() - 1);
    }
    URI uri;
    try {
      uri = URI.create(b);
    } catch (IllegalArgumentException e) {
      throw new NodeError("The GOWA service's base URL is not valid");
    }
    if (uri.getScheme() == null
        || !(uri.getScheme().equalsIgnoreCase("http") || uri.getScheme().equalsIgnoreCase("https"))
        || uri.getHost() == null) {
      throw new NodeError("The GOWA service's base URL must start with http:// or https://");
    }
    if (uri.getRawUserInfo() != null) {
      throw new NodeError(
          "The GOWA service's base URL holds a user or password: put them in their own fields");
    }
    this.base = b;
    this.origin = uri.getScheme() + "://" + uri.getRawAuthority(); // scheme, host and port, no path
    boolean auth = !blank(username); // GOWA may run without Basic auth: no user, no header
    this.authorization =
        auth
            ? "Basic "
                + Base64.getEncoder()
                    .encodeToString(
                        ((username == null ? "" : username)
                                + ":"
                                + (password == null ? "" : password))
                            .getBytes(StandardCharsets.UTF_8))
            : null;
    this.password = blank(password) ? null : password;
    this.device = blank(device) ? null : device.strip();
    this.skipTlsChecks = skipTlsChecks;
    this.timeout = timeout;
    this.sleeper = sleeper;
  }

  /** The device id sent as X-Device-Id, or null. */
  String device() {
    return device;
  }

  /**
   * A call with a JSON body (or none); GOWA's {@code results}, or {@code {ok: true, message}} when
   * the answer has none.
   */
  JsonNode results(String method, String path, Map<String, String> query, JsonNode body)
      throws GowaException, NodeError {
    byte[] bytes = body == null ? null : JSON.writeValueAsBytes(body);
    Raw raw = raw(method, path, query, bytes, body == null ? null : "application/json");
    return results(raw);
  }

  /** A call with a multipart body; GOWA's {@code results}. */
  JsonNode results(String method, String path, Multipart form) throws GowaException, NodeError {
    return results(raw(method, path, null, form.body(), form.contentType()));
  }

  /** The {@code results} of an answer's envelope. */
  static JsonNode results(Raw raw) throws NodeError {
    JsonNode answer;
    try {
      answer = raw.json();
    } catch (RuntimeException e) {
      if (Json.isTooDeep(e)) {
        throw new NodeError("GOWA's answer is " + Json.TOO_DEEP_TEXT, e);
      }
      throw new NodeError("GOWA's answer is not JSON");
    }
    JsonNode results = answer.get("results");
    if (results == null || results.isNull()) {
      ObjectNode ok = JsonNodeFactory.instance.objectNode().put("ok", true);
      if (answer.path("message").isString()) {
        ok.put("message", answer.path("message").asString());
      }
      return ok;
    }
    return results;
  }

  /** One call on a path of the base URL, with throttling handled. */
  Raw raw(String method, String path, Map<String, String> query, byte[] body, String contentType)
      throws GowaException, NodeError {
    return raw(method, path, query, body, contentType, MAX_ANSWER_BYTES);
  }

  /** As above, reading at most {@code maxBytes} of the answer. */
  Raw raw(
      String method,
      String path,
      Map<String, String> query,
      byte[] body,
      String contentType,
      long maxBytes)
      throws GowaException, NodeError {
    return raw(method, url(checked(path), query), body, contentType, maxBytes, null);
  }

  /**
   * As above, the answer a file read under working memory into {@code into} (see {@link
   * Downloads}), at most {@link #MAX_DOWNLOAD_BYTES}: it is held there until {@link
   * Downloads#attach} puts it on the message.
   */
  Raw download(
      String method,
      String path,
      Map<String, String> query,
      byte[] body,
      String contentType,
      Downloads into)
      throws GowaException, NodeError {
    return raw(method, url(checked(path), query), body, contentType, MAX_DOWNLOAD_BYTES, into);
  }

  /**
   * A file on the server's origin (scheme, host and port; no base path), read into {@code into},
   * at most {@link #MAX_DOWNLOAD_BYTES}.
   */
  Raw downloadOnOrigin(String absolutePath, Downloads into) throws GowaException, NodeError {
    return raw("GET", origin + checked(absolutePath), null, null, MAX_DOWNLOAD_BYTES, into);
  }

  /** A GET of a path on the base URL, reading at most {@code maxBytes}. */
  Raw get(String path, long maxBytes) throws GowaException, NodeError {
    return raw("GET", url(checked(path), null), null, null, maxBytes, null);
  }

  /** As above, a file read into {@code into}, at most {@link #MAX_DOWNLOAD_BYTES}. */
  Raw download(String path, Downloads into) throws GowaException, NodeError {
    return raw("GET", url(checked(path), null), null, null, MAX_DOWNLOAD_BYTES, into);
  }

  /** The credentials only ever go to the GOWA server itself. */
  private static String checked(String path) throws NodeError {
    if (!onServer(path)) {
      throw new NodeError(
          "The path must start with a single / and stay on the GOWA server (no scheme, no ..,"
              + " no #, no %2f, %5c or \\)");
    }
    return path;
  }

  /**
   * The last check before a call goes out with the Basic auth: the whole address must parse, have
   * no user info, and be on exactly the scheme, host and port of the base URL (the only host on the
   * allow-list). Every call passes here, after its path passed {@link #onServer}; together they are
   * the plugin's one origin check. The error names the address (the credentials are in a header,
   * never in it).
   */
  void checkAddress(String url) throws NodeError {
    URI u;
    try {
      u = new URI(url);
    } catch (java.net.URISyntaxException e) {
      throw new NodeError("Invalid address " + url + ": " + e.getReason());
    }
    String scheme = u.getScheme() == null ? "" : u.getScheme();
    if (u.getRawUserInfo() != null
        || u.getHost() == null
        || !(scheme + "://" + u.getRawAuthority()).equalsIgnoreCase(origin)) {
      throw new NodeError(
          "The credentials are only sent to the GOWA server (" + origin + "), not to " + url);
    }
  }

  /**
   * Whether a path stays on the GOWA server, under the base URL: it starts with a single /, holds
   * no scheme and no #, no encoded slash or backslash (%2f, %5c) and no literal \\ before the
   * query, and no segment before the query is .. (also percent-encoded, as %2e%2e, .%2e or %2e., in
   * any case, and also when a ; or : and more follow it, plain or as %3b or %3a), which a proxy in
   * front of GOWA could resolve to a path outside the base path.
   */
  static boolean onServer(String path) {
    if (path == null
        || !path.startsWith("/")
        || path.startsWith("//")
        || path.contains("://")
        || path.indexOf('#') >= 0) {
      return false;
    }
    int q = path.indexOf('?');
    String p = q < 0 ? path : path.substring(0, q);
    String lower = p.toLowerCase(java.util.Locale.ROOT);
    if (lower.contains("%2f") || lower.contains("%5c") || p.indexOf('\\') >= 0) {
      return false; // an encoded / or \ that a proxy decodes could make a .. segment
    }
    // a server or proxy may cut a ;parameter (or what follows a :) off a segment, leaving ..
    for (String segment : lower.replace("%3a", ";").replace("%3b", ";").split("/", -1)) {
      if (segment.replaceFirst("[;:].*", "").replace("%2e", ".").equals("..")) {
        return false;
      }
    }
    return true;
  }

  private Raw raw(
      String method, String url, byte[] body, String contentType, long maxBytes, Downloads into)
      throws GowaException, NodeError {
    checkAddress(url);
    if (!skipTlsChecks) {
      return raw(
          checked(builders.of(TlsTrust.VERIFIED)), method, url, body, contentType, maxBytes, into);
    }
    // The client that skips the checks lives for this one call only (all its tries), and is shut
    // down at once, so nothing of it outlives the call.
    HttpClient client = build(builders.of(TlsTrust.UNVERIFIED));
    try {
      return raw(client, method, url, body, contentType, maxBytes, into);
    } finally {
      client.shutdownNow();
    }
  }

  private Raw raw(
      HttpClient client,
      String method,
      String url,
      byte[] body,
      String contentType,
      long maxBytes,
      Downloads into)
      throws GowaException, NodeError {
    for (int attempt = 1; ; attempt++) {
      HttpResponse<InputStream> response;
      byte[] data;
      try {
        HttpRequest.Builder b =
            HttpRequest.newBuilder(URI.create(url)).header("Accept", "*/*");
        if (authorization != null) {
          b.header("Authorization", authorization);
        }
        if (device != null) {
          b.header("X-Device-Id", device);
        }
        if (contentType != null) {
          b.header("Content-Type", contentType);
        }
        b.method(
            method,
            body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        // the time limit bounds the answer's start; the body only has an idle limit
        response = BodyTime.send(client, b.build(), timeout);
        int got = response.statusCode();
        if (into == null) {
          data = read(BodyTime.idle(response.body(), timeout), maxBytes);
        } else if (got >= 200 && got < 300) {
          // A file: room for it is reserved before it is read, and it is read into that room.
          try (InputStream in = BodyTime.idle(response.body(), timeout)) {
            data =
                into.read(
                    in,
                    response.headers().firstValueAsLong("content-length").orElse(-1),
                    maxBytes,
                    timeout);
          } catch (com.modcron.node.Overloaded noRoom) {
            if (idempotent(method)) {
              throw noRoom;
            }
            // sent, and no working memory to read the answer: it may have been carried out
            throw new NodeError(
                "No working memory to read GOWA's answer now: " + noRoom.getMessage()
                    + NOT_REPEATED);
          }
        } else {
          // GOWA's error answer, never a file: read as a JSON answer is.
          data = read(BodyTime.idle(response.body(), timeout), MAX_ANSWER_BYTES);
        }
      } catch (IllegalArgumentException e) {
        throw new NodeError("The GOWA address, path or device id is not valid");
      } catch (java.net.http.HttpConnectTimeoutException e) {
        throw new NodeError("Could not connect to GOWA within 10 seconds"); // nothing was sent
      } catch (BodyTime.Stalled e) {
        throw new NodeError("GOWA stopped sending the answer: " + e.getMessage() + unknown(method));
      } catch (Downloads.AnswerEnded e) {
        throw new NodeError(e.getMessage() + unknown(method));
      } catch (java.net.http.HttpTimeoutException e) {
        throw new NodeError(
            "GOWA did not answer within " + timeout.toSeconds() + " seconds" + unknown(method));
      } catch (javax.net.ssl.SSLException e) {
        throw new NodeError(
            "The TLS connection to GOWA failed (" + e.getClass().getSimpleName() + ")");
      } catch (IOException e) {
        if (e.getClass() == IOException.class && e.getCause() != null && e.getMessage() != null) {
          // the server's own words (the outbound proxy refused, or the certificate is not trusted)
          boolean tls = e.getCause() instanceof javax.net.ssl.SSLException;
          throw new NodeError(
              (tls ? "The TLS connection to GOWA failed: " : "The call to GOWA failed: ")
                  + e.getMessage()
                  + (tls || refused(e) ? "" : unknown(method)));
        }
        throw new NodeError(
            "The call to GOWA failed: "
                + e.getClass().getSimpleName()
                + (refused(e) ? "" : unknown(method)));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new NodeError("The call to GOWA was interrupted");
      }
      int status = response.statusCode();
      Map<String, String> h = new LinkedHashMap<>();
      response.headers().map().forEach((k, v) -> h.put(k.toLowerCase(), String.join(", ", v)));
      if (status >= 200 && status < 300) {
        return new Raw(status, h, data);
      }
      if (retryable(method, status) && attempt < MAX_TRIES) {
        try {
          sleeper.sleep(waitMillis(h.get("retry-after"), attempt));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new NodeError("The call to GOWA was interrupted");
        }
        continue;
      }
      GowaException failure = error(status, data);
      if (status >= 500 && !idempotent(method)) {
        throw new GowaException(status, failure.code(), failure.getMessage() + unknown(method));
      }
      throw failure;
    }
  }

  /** What is added to an error when a call that is not safe to repeat may have been carried out. */
  static final String NOT_REPEATED =
      "; the request may or may not have been carried out (not repeated, as it is not safe to"
          + " repeat)";

  private static String unknown(String method) {
    return idempotent(method) ? "" : NOT_REPEATED;
  }

  /** Whether the connection was never made, so nothing of the request was sent. */
  static boolean refused(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof java.net.ConnectException
          || t instanceof java.net.UnknownHostException
          || t instanceof java.net.NoRouteToHostException) {
        return true;
      }
    }
    return false;
  }

  /** Whether doing the call twice has the same effect as doing it once. */
  static boolean idempotent(String method) {
    return switch (method.toUpperCase(java.util.Locale.ROOT)) {
      case "GET", "HEAD", "PUT", "DELETE" -> true;
      default -> false;
    };
  }

  /**
   * Whether an error answer is worth another try. A 429 was refused, so any method may be sent
   * again. A 502, 503 or 504 often comes from a proxy that gave up waiting for GOWA after GOWA did
   * the work, and GOWA has no idempotency key, so only a method that is safe to repeat is sent
   * again: a POST would send the WhatsApp message, or create the group, twice.
   */
  static boolean retryable(String method, int status) {
    if (status == 429) {
      return true;
    }
    return idempotent(method) && (status == 502 || status == 503 || status == 504);
  }

  /** Reads at most {@code limit} bytes; a longer answer is an error. */
  static byte[] read(InputStream in, long limit) throws IOException, NodeError {
    try (in) {
      byte[] data = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, limit + 1));
      if (data.length > limit) {
        throw new NodeError("GOWA's answer is larger than " + limit / (1024 * 1024) + " MB");
      }
      return data;
    }
  }

  /** How long to wait: what Retry-After says (seconds), else 1, 2, 4 ... seconds; at most 60. */
  static long waitMillis(String retryAfter, int attempt) {
    long seconds = 1L << Math.min(attempt - 1, 6);
    if (retryAfter != null && retryAfter.strip().matches("\\d+")) {
      seconds = Long.parseLong(retryAfter.strip());
    }
    return Math.min(MAX_WAIT_SECONDS, Math.max(0, seconds)) * 1000;
  }

  /** GOWA's error answers: {@code {code, message, results}}; code may be a word or a number. */
  GowaException error(int status, byte[] body) {
    String code = "";
    String message = "";
    try {
      JsonNode e = JSON.readTree(body);
      if (e != null && e.isObject()) {
        JsonNode c = e.path("code");
        code = c.isValueNode() && !c.isNull() ? c.asString() : "";
        JsonNode m = e.path("message");
        message = m.isValueNode() && !m.isNull() ? m.asString() : "";
      }
    } catch (RuntimeException ignored) {
      // Not JSON: keep the text below.
    }
    if (message.isEmpty()) {
      String text = new String(body, StandardCharsets.UTF_8).strip().replaceAll("\\s+", " ");
      message = text.isEmpty() ? "no message" : text.substring(0, Math.min(300, text.length()));
    }
    return new GowaException(status, scrub(code), scrub(message));
  }

  /** Removes the password (and the Basic auth value) from a text GOWA sent back. */
  String scrub(String text) {
    String t = text;
    if (!blank(password)) {
      t = t.replace(password, "***");
    }
    if (authorization != null) {
      t = t.replace(authorization.substring("Basic ".length()), "***");
    }
    return t;
  }

  /** A full address from a path such as {@code /send/message}. */
  String url(String path, Map<String, String> query) {
    String u = base + path;
    if (query == null || query.isEmpty()) {
      return u;
    }
    StringBuilder b = new StringBuilder(u);
    char sep = u.contains("?") ? '&' : '?';
    for (Map.Entry<String, String> e : query.entrySet()) {
      if (e.getValue() == null) {
        continue;
      }
      b.append(sep);
      sep = '&';
      b.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
          .append('=')
          .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8).replace("+", "%20"));
    }
    return b.toString();
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
