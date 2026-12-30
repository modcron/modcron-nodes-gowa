// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.nodes.gowa.FakeGowa.Reply;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class GowaRequestTest extends GowaTestBase {
  static final GowaRequest NODE = new GowaRequest();

  static GowaRequest.Config req(Object... pairs) {
    Map<String, Object> m = new HashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((String) pairs[i], pairs[i + 1]);
    }
    return config(GowaRequest.Config.class, m);
  }

  @Test
  void anyCallWithQueryJsonBodyAuthAndDevice() throws Exception {
    gowa.on("POST", "/newsletter/follow", Reply.results("{\"followed\":true}"));
    JsonNode r =
        result(
            NODE,
            req(
                "method", "POST",
                "path", "/newsletter/{{payload.what}}",
                "query", Map.of("x", "{{payload.n}}", "empty", ""),
                "bodyType", "json",
                "json", "{\"newsletter_id\":\"{{payload.id}}\"}",
                "device", "dev-9"),
            "{\"what\":\"follow\",\"n\":\"1 2\",\"id\":\"123@newsletter\"}");
    assertThat(r.path("status").asInt()).isEqualTo(200);
    assertThat(r.path("body").path("results").path("followed").asBoolean()).isTrue();
    var s = gowa.last();
    assertThat(s.params()).containsExactly(Map.entry("x", "1 2"));
    assertThat(s.body().toString()).isEqualTo("{\"newsletter_id\":\"123@newsletter\"}");
    assertThat(s.header("authorization")).isEqualTo(BASIC);
    assertThat(s.header("x-device-id")).isEqualTo("dev-9");
  }

  @Test
  void aMultipartBodyFromAttachments() throws Exception {
    gowa.on("POST", "/user/avatar", Reply.results("null"));
    byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 9};
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("note", "{{payload.note}}");
    Message in =
        TestMessage.of("{\"note\":\"new face\"}").withAttachment("me.jpg", "image/jpeg", jpeg);
    Message out =
        run(
            NODE,
            req(
                "method", "POST",
                "path", "/user/avatar",
                "bodyType", "multipart",
                "formFields", fields,
                "formFiles", Map.of("avatar", "me.jpg")),
            in);
    var s = gowa.last();
    assertThat(s.fields()).containsExactly(Map.entry("note", "new face"));
    assertThat(s.file("avatar").filename()).isEqualTo("me.jpg");
    assertThat(s.file("avatar").data()).isEqualTo(jpeg);
    assertThat(out.payload().path("body").path("code").asString()).isEqualTo("SUCCESS");
  }

  @Test
  void anAnswerKeptAsAnAttachment() throws Exception {
    byte[] csv = "jid,name\n628,Ann\n".getBytes();
    gowa.on("GET", "/group/participants/export", Reply.bytes("text/csv", csv));
    Message out =
        run(
            NODE,
            req(
                "path", "/group/participants/export",
                "query", Map.of("group_id", "120363@g.us"),
                "answerAttachment", "members.csv"),
            TestMessage.of("{}"));
    assertThat(out.attachments().get("members.csv").copyBytes()).isEqualTo(csv);
    assertThat(out.payload().toString())
        .isEqualTo(
            "{\"status\":200,\"contentType\":\"text/csv\",\"size\":"
                + csv.length
                + ",\"attachment\":\"members.csv\"}");
  }

  @Test
  void anEmptyAnswerIsAnEmptyObject() throws Exception {
    gowa.on("DELETE", "/devices/d1", new Reply(204, new byte[0], Map.of()));
    JsonNode r = result(NODE, req("method", "DELETE", "path", "/devices/d1"), "{}");
    assertThat(r.toString()).isEqualTo("{\"status\":204,\"body\":{}}");
  }

  @Test
  void errorsAndBadInputGoToTheErrorOutput() {
    gowa.on("GET", "/app/devices", Reply.error(401, "401", "Unauthorized access"));
    Message in = TestMessage.of("{}");
    assertThat(error(NODE, req("path", "/app/devices"), in))
        .isEqualTo("GOWA answered 401 401: Unauthorized access");
    assertThat(error(NODE, req("path", "https://evil.example/x"), in)).contains("single /");
    assertThat(error(NODE, req("path", "//evil.example/x"), in)).contains("single /");
    assertThat(error(NODE, req("path", "relative/x"), in)).contains("single /");
    assertThat(
            error(NODE, req("path", "{{payload.p}}"), TestMessage.of("{\"p\":\"http://evil/x\"}")))
        .contains("single /");
    assertThat(
            error(
                NODE, req("method", "POST", "path", "/x", "bodyType", "json", "json", "{bad"), in))
        .contains("not valid JSON");
    assertThat(
            error(
                NODE,
                req(
                    "method",
                    "POST",
                    "path",
                    "/x",
                    "bodyType",
                    "multipart",
                    "formFiles",
                    Map.of("f", "none")),
                in))
        .isEqualTo("The Modcron message has no attachment named none");
    gowa.on("GET", "/statics/x.html", Reply.bytes("text/html", "<p>".getBytes()));
    assertThat(error(NODE, req("path", "/statics/x.html"), in)).contains("not JSON");
    assertThat(gowa.seen).hasSize(2);
  }

  @Test
  void pathsThatWouldLeaveTheBasePathAreRefused() {
    Message in = TestMessage.of("{\"p\":\"/gowa/%2E%2e/admin\"}");
    for (String path :
        List.of(
            "/../other/x",
            "/a/..",
            "/a/%2e%2e/x",
            "/a/%2E%2E/x",
            "/a/.%2e/x",
            "/a/%2e./x",
            "/a/x#frag",
            "/a/%2e%2e%2fother",
            "/a/%2F..",
            "/a/%5c..",
            "/a\\..\\x",
            "{{payload.p}}")) {
      // A backslash is refused by Path.renderUrlPath itself, before the plugin's own check.
      assertThat(error(NODE, req("path", path), in))
          .as(path)
          .containsAnyOf("no ..", "must not hold a '\\'");
    }
    assertThat(gowa.seen).isEmpty();
  }

  @Test
  void dotsInsideNamesAndAfterTheQueryAreFine() throws Exception {
    gowa.any("{}");
    result(NODE, req("path", "/statics/a..b/..c/x?next=../y"), "{}");
    assertThat(gowa.last().path()).isEqualTo("/statics/a..b/..c/x");
    assertThat(gowa.last().query()).isEqualTo("next=../y");
  }

  @Test
  void onServerChecksEverySegment() {
    // a server or proxy that cuts what follows ; or : off a segment would be left with ..
    for (String path :
        new String[] {"/a/..;/b", "/a/..;x=1/b", "/a/..%3b/b", "/a/..%3B/b", "/a/%2e%2e%3b/b",
          "/a/.%2E;/b", "/a/..:x/b", "/a/..%3a/b", "/a/..%3A/b", "/a/..;?x=1"}) {
      assertThat(GowaClient.onServer(path)).as(path).isFalse();
    }
    assertThat(GowaClient.onServer("/user/628:12@s.whatsapp.net")).isTrue();
    assertThat(GowaClient.onServer("/a/b;x=1/c%3ad")).isTrue();
    assertThat(GowaClient.onServer("/a?x=..;")).isTrue();
    assertThat(GowaClient.onServer("/send/message")).isTrue();
    assertThat(GowaClient.onServer("/a/./b")).isTrue();
    assertThat(GowaClient.onServer("/a/%2e%2e%2f/b")).isFalse(); // nginx decodes %2F: ../
    assertThat(GowaClient.onServer("/a/%2F/b")).isFalse();
    assertThat(GowaClient.onServer("/a/%5c/b")).isFalse();
    assertThat(GowaClient.onServer("/a/%5C/b")).isFalse();
    assertThat(GowaClient.onServer("/a\\..\\b")).isFalse();
    assertThat(GowaClient.onServer("/a/b?x=%2f%5c\\")).isTrue(); // after the query is fine
    assertThat(GowaClient.onServer("/a/%2e%2E")).isFalse();
    assertThat(GowaClient.onServer("/a/..?x")).isFalse();
    assertThat(GowaClient.onServer("/a?x#y")).isFalse();
    assertThat(GowaClient.onServer(null)).isFalse();
  }

  @Test
  void validates() {
    var d = TestHost.draft(false, false, Set.of());
    assertThat(NODE.validate(req(), d)).isEmpty();
    assertThat(NODE.validate(req("path", "http://x/y"), d))
        .extracting("field")
        .containsExactly("path");
    assertThat(NODE.validate(req("path", "/a/.%2E/b"), d))
        .extracting("field")
        .containsExactly("path");
    assertThat(NODE.validate(req("method", "TRACE"), d))
        .extracting("field")
        .containsExactly("method");
  }

  // ------------------------------------------------ templates in the path

  static String pj(String key, String value) {
    return GowaClient.JSON.createObjectNode().put(key, value).toString();
  }

  @Test
  void aValueInThePathIsEncodedAsOnePiece() throws Exception {
    gowa.any("{}");
    result(NODE, req("path", "/message/{{payload.id}}/read"), pj("id", "AB+c=d e@s.whatsapp.net"));
    assertThat(gowa.last().path()).isEqualTo("/message/AB%2Bc%3Dd%20e%40s.whatsapp.net/read");
    // A value holding / becomes %2F, which GOWA's own rule refuses (a proxy could decode it).
    Message slash = TestMessage.of(pj("id", "a/b"));
    assertThat(error(NODE, req("path", "/message/{{payload.id}}/read"), slash)).contains("no %2f");
    assertThat(gowa.seen).hasSize(1);
  }

  @Test
  void aPathFromTheMessageNeedsTripleBraces() throws Exception {
    gowa.any("{}");
    String in = "{\"path\":\"/app/devices\",\"q\":\"a&b\"}";
    result(NODE, req("path", "{{{payload.path}}}?x={{payload.q}}"), in);
    assertThat(gowa.last().path()).isEqualTo("/app/devices");
    assertThat(gowa.last().query()).isEqualTo("x=a%26b");
    assertThat(error(NODE, req("path", "{{payload.path}}?x={{payload.q}}"), TestMessage.of(in)))
        .contains("single /");
    result(NODE, req("path", "{{payload.path}}"), in); // the only placeholder: as it is
    assertThat(gowa.seen).hasSize(2);
  }

  @Test
  void theOriginCheckRefusesEveryWayOut() throws Exception {
    try (var other = new FakeGowa()) {
      other.any("{}");
      String evil = other.base().substring("http://".length());
      for (String v :
          List.of(
              "@" + evil + "/x",
              "//" + evil + "/x",
              "." + evil + "/x",
              other.base() + "/x",
              "/../x",
              "/a/%2e%2e/x",
              "/a/%2E%2E/x")) {
        assertThat(error(NODE, req("path", "{{{payload.p}}}"), TestMessage.of(pj("p", v))))
            .as(v)
            .contains("single /");
      }
      assertThat(other.seen).isEmpty();
      assertThat(gowa.seen).isEmpty();
    }
  }

  @Test
  void theClientChecksTheWholeAddress() throws Exception {
    var c =
        new GowaClient(
            TestBuilders.INSTANCE,
            gowa.base() + "/gowa", "u", "p", "", false, java.time.Duration.ofSeconds(5), m -> {});
    String hostPort = gowa.base().substring("http://".length());
    for (String bad :
        List.of(
            "http://" + hostPort + "@evil.example/gowa/x",
            "http://" + hostPort + ".evil.example/gowa/x",
            "https://evil.example/gowa/x",
            "http://u@" + hostPort + "/gowa/x",
            "https://" + hostPort + "/gowa/x",
            "//evil.example/x",
            "http://" + hostPort + "/gowa/a b")) {
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> c.checkAddress(bad))
          .as(bad)
          .isInstanceOf(com.modcron.node.NodeError.class)
          .satisfies(e -> assertThat(e.getMessage()).doesNotContain("dTpw")); // base64 of u:p
    }
    c.checkAddress(gowa.base() + "/gowa/app/devices?x=1");
    // Paths with .. are caught before, by onServer.
    assertThat(GowaClient.onServer("/a/%2e%2e/x")).isFalse();
  }

  static GowaRequest.Config getPath(String path) {
    return req("service", "gowa", "method", "GET", "path", path);
  }

  @Test
  void validateUsesTheUrlPathRules() {
    var d = TestHost.draft(false, false, Set.of());
    assertThat(NODE.validate(getPath("/message/{{payload.id}}/read"), d)).isEmpty();
    assertThat(NODE.validate(getPath("{{{payload.path}}}?x={{payload.q}}"), d)).isEmpty();
    assertThat(NODE.validate(getPath("{{payload.path}}"), d)).isEmpty();
    assertThat(NODE.validate(getPath("{{payload.path}}?x={{payload.q}}"), d))
        .singleElement()
        .satisfies(p -> assertThat(p.message()).contains("{{{payload.path}}}"));
    assertThat(NODE.validate(getPath("/x/{{payload.q"), d)).hasSize(1);
  }

  static long httpClientWorkers() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(t -> t.getName().matches("HttpClient-.*-Worker.*"))
        .count();
  }

  @Test
  void aBurstOfParallelCallsDoesNotGrowThePlatformThreads() throws Exception {
    gowa.any("{}");
    long before = httpClientWorkers();
    var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    var calls = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
    for (int i = 0; i < 200; i++) {
      // Every other call uses the per-call trust-all client, which is shut down after the call.
      boolean skipTls = i % 2 == 0;
      calls.add(
          pool.submit(() ->
              new GowaClient(
                      TestBuilders.INSTANCE,
                      gowa.base(), "u", "p", "", skipTls, java.time.Duration.ofSeconds(10), m -> {})
                  .get("/user/my/privacy", 10_000)
                  .status()));
    }
    for (var call : calls) {
      assertThat(call.get()).isEqualTo(200);
    }
    pool.shutdown();
    assertThat(httpClientWorkers()).isLessThanOrEqualTo(before);
  }
}
