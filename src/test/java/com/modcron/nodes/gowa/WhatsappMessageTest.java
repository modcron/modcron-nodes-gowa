// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.nodes.gowa.FakeGowa.Reply;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class WhatsappMessageTest extends GowaTestBase {
  static final WhatsappMessage NODE = new WhatsappMessage();
  static final byte[] OGG = {'O', 'g', 'g', 'S', 0, 2, (byte) 0xfe};

  static WhatsappMessage.Config op(String operation, Object... pairs) {
    Map<String, Object> m = new HashMap<>();
    m.put("operation", operation);
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((String) pairs[i], pairs[i + 1]);
    }
    return config(WhatsappMessage.Config.class, m);
  }

  @Test
  void eachSimpleOperationPostsToItsPathWithTheChat() throws Exception {
    gowa.any("{\"message_id\":\"3EB0AA\",\"status\":\"ok\"}");
    Map<String, String> paths =
        Map.of(
            "revoke", "revoke",
            "delete", "delete",
            "read", "read",
            "star", "star",
            "unstar", "unstar");
    for (var e : paths.entrySet()) {
      JsonNode r = result(NODE, op(e.getKey()), EVENT);
      var s = gowa.last();
      assertThat(s.method() + " " + s.path()).isEqualTo("POST /message/3EB0AA/" + e.getValue());
      assertThat(s.body().toString()).isEqualTo("{\"phone\":\"628222@s.whatsapp.net\"}");
      assertThat(s.header("x-device-id")).isEqualTo("dev-1");
      assertThat(r.path("status").asString()).isEqualTo("ok");
    }
  }

  @Test
  void reactEditAndForward() throws Exception {
    gowa.any("{}");
    result(NODE, op("react", "emoji", "🎉"), EVENT);
    assertThat(gowa.last().path()).isEqualTo("/message/3EB0AA/reaction");
    assertThat(gowa.last().body().toString())
        .isEqualTo("{\"phone\":\"628222@s.whatsapp.net\",\"emoji\":\"🎉\"}");

    result(NODE, op("react", "emoji", ""), EVENT);
    assertThat(gowa.last().body().path("emoji").asString()).isEmpty();

    result(NODE, op("edit", "text", "fixed: {{payload.payload.body}}"), EVENT);
    assertThat(gowa.last().path()).isEqualTo("/message/3EB0AA/update");
    assertThat(gowa.last().body().toString())
        .isEqualTo("{\"phone\":\"628222@s.whatsapp.net\",\"message\":\"fixed: hi\"}");

    result(NODE, op("forward", "forwardTo", "120363@g.us"), EVENT);
    assertThat(gowa.last().path()).isEqualTo("/message/3EB0AA/forward");
    assertThat(gowa.last().body().toString()).isEqualTo("{\"phone\":\"120363@g.us\"}");
  }

  @Test
  void idsAreEncodedInThePath() throws Exception {
    gowa.any("{}");
    result(NODE, op("read", "messageId", "a b+c"), EVENT);
    assertThat(gowa.last().path()).isEqualTo("/message/a%20b%2Bc/read");
  }

  @Test
  void anIdWithASlashOrBackslashIsRefusedNotSent() {
    // Encoded as %2F or %5C, which a proxy could decode; WhatsApp message ids are hex.
    assertThat(error(NODE, op("read", "messageId", "a/../b"), TestMessage.of(EVENT)))
        .contains("%2f");
    assertThat(error(NODE, op("read", "messageId", "a\\b"), TestMessage.of(EVENT))).contains("%2f");
    assertThat(gowa.seen).isEmpty();
  }

  @Test
  void downloadFetchesTheFileFromTheGowaServerAndAddsItAsAnAttachment() throws Exception {
    gowa.on(
        "GET",
        "/message/3EB0AA/download",
        Reply.results(
            "{\"status\":\"ok\",\"message_id\":\"3EB0AA\",\"media_type\":\"audio\","
                + "\"filename\":\"audio.ogg\",\"file_path\":\"statics/media/628/audio.ogg\","
                + "\"file_url\":\"http://localhost:3000/statics/media/628/audio.ogg\","
                + "\"file_size\":7}"));
    gowa.on("GET", "/statics/media/628/audio.ogg", Reply.bytes("audio/ogg", OGG));
    Message out = run(NODE, op("download"), TestMessage.of(EVENT));
    var first = gowa.seen.get(0);
    assertThat(first.params()).containsExactly(Map.entry("phone", "628222@s.whatsapp.net"));
    var second = gowa.seen.get(1);
    assertThat(second.path()).isEqualTo("/statics/media/628/audio.ogg");
    assertThat(second.header("authorization")).isEqualTo(BASIC);
    assertThat(out.attachments()).containsKey("audio.ogg");
    assertThat(out.attachments().get("audio.ogg").copyBytes()).isEqualTo(OGG);
    assertThat(out.attachments().get("audio.ogg").contentType()).isEqualTo("audio/ogg");
    assertThat(out.payload().path("attachment").asString()).isEqualTo("audio.ogg");
    assertThat(out.payload().path("media_type").asString()).isEqualTo("audio");
  }

  @Test
  void downloadUsesFilePathUnderTheBasePathWhenThereIsNoUrl() throws Exception {
    service = new GowaService(gowa.base() + "/gowa", USER, PASSWORD, null, false);
    gowa.on(
        "GET",
        "/gowa/message/3EB0AA/download",
        Reply.results("{\"filename\":\"x.ogg\",\"file_path\":\"statics/media/a b.ogg\"}"));
    gowa.on("GET", "/gowa/statics/media/a%20b.ogg", Reply.bytes("audio/ogg", OGG));
    Message out = run(NODE, op("download", "attachmentName", "voice"), TestMessage.of(EVENT));
    assertThat(out.attachments().get("voice").copyBytes()).isEqualTo(OGG);
  }

  @Test
  void downloadRefusesFilesOutsideTheStatics() {
    gowa.on(
        "GET", "/message/3EB0AA/download", Reply.results("{\"file_path\":\"../../etc/passwd\"}"));
    assertThat(error(NODE, op("download"), TestMessage.of(EVENT))).contains("outside its statics");
    assertThat(gowa.seen).hasSize(1);
  }

  @Test
  void downloadNeverSendsTheCredentialsToAnotherHost() {
    gowa.on(
        "GET",
        "/message/3EB0AA/download",
        Reply.results("{\"file_url\":\"http://evil.example//evil.example/x.ogg\"}"));
    assertThat(error(NODE, op("download"), TestMessage.of(EVENT))).contains("single /");
    assertThat(gowa.seen).hasSize(1);
  }

  @Test
  void downloadRefusesAFileUrlThatLeavesTheBasePath() throws Exception {
    for (String url :
        List.of(
            "https://host/gowa/../other/x",
            "https://host/gowa/%2e%2E/other/x",
            "https://host/gowa/.%2e/other/x",
            "https://host/gowa/%2e%2e%2fother/x",
            "https://host/gowa/%5C..%5Cother/x")) {
      freshFake();
      gowa.on("GET", "/message/3EB0AA/download", Reply.results("{\"file_url\":\"" + url + "\"}"));
      assertThat(error(NODE, op("download"), TestMessage.of(EVENT))).as(url).contains("no ..");
      assertThat(gowa.seen).as(url).hasSize(1);
    }
  }

  @Test
  void downloadErrorsAreReported() {
    gowa.on(
        "GET", "/message/3EB0AA/download", Reply.error(404, "404", "Message or media not found"));
    assertThat(error(NODE, op("download"), TestMessage.of(EVENT)))
        .isEqualTo("GOWA answered 404 404: Message or media not found");
  }

  @Test
  void missingIdsAreErrors() {
    assertThat(error(NODE, op("read", "messageId", ""), TestMessage.of("{}")))
        .isEqualTo("There is no WhatsApp message id");
    assertThat(error(NODE, op("read"), TestMessage.of("{\"payload\":{\"id\":\"x\"}}")))
        .isEqualTo("There is no chat");
    assertThat(error(NODE, op("edit", "text", ""), TestMessage.of(EVENT)))
        .isEqualTo("There is no new text");
    assertThat(gowa.seen).isEmpty();
  }

  @Test
  void validates() {
    var d = TestHost.draft(false, false, Set.of());
    assertThat(NODE.validate(op("read"), d)).isEmpty();
    assertThat(WhatsappSendTest.fields(NODE.validate(op("forward"), d)))
        .containsExactly("forwardTo");
    assertThat(WhatsappSendTest.fields(NODE.validate(op("edit"), d))).containsExactly("text");
    assertThat(WhatsappSendTest.fields(NODE.validate(op("read", "chat", ""), d)))
        .isEqualTo(List.of("chat"));
  }
}
