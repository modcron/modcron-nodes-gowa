// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.node.Problem;
import com.modcron.nodes.gowa.FakeGowa.Reply;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class WhatsappSendTest extends GowaTestBase {
  static final WhatsappSend NODE = new WhatsappSend();
  static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0, 1, 2, (byte) 0xff, '\r', '\n'};

  @BeforeEach
  void answers() {
    gowa.any("{\"message_id\":\"3EB0NEW\",\"status\":\"sent\"}");
  }

  static WhatsappSend.Config send(String operation, Object... pairs) {
    Map<String, Object> m = new HashMap<>();
    m.put("operation", operation);
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((String) pairs[i], pairs[i + 1]);
    }
    return config(WhatsappSend.Config.class, m);
  }

  Message withPhoto() {
    return TestMessage.of(EVENT).withAttachment("photo.png", "image/png", PNG);
  }

  @Test
  void aTextIsNotSentAgainAfterA5xxButIsAfterA429() throws Exception {
    for (int status : new int[] {500, 502, 503, 504}) {
      freshFake();
      gowa.on("POST", "/send/message", Reply.error(status, "TIMEOUT", "upstream timed out"));
      assertThat(error(NODE, send("text", "text", "hi"), TestMessage.of(EVENT)))
          .isEqualTo(
              "GOWA answered "
                  + status
                  + " TIMEOUT: upstream timed out; the request may or may not have been carried"
                  + " out (not repeated, as it is not safe to repeat)");
      assertThat(gowa.seen).as("POSTs after a " + status).hasSize(1);
      assertThat(sleeps).isEmpty();
    }
    freshFake();
    java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
    gowa.on(
        "POST",
        "/send/message",
        s ->
            n.incrementAndGet() == 1
                ? Reply.error(429, "TOO_MANY", "slow down")
                : Reply.json(200, "{\"results\":{\"message_id\":\"3EB0\"}}"));
    run(NODE, send("text", "text", "hi"), TestMessage.of(EVENT));
    assertThat(gowa.seen).hasSize(2);
  }

  @Test
  void textGoesToTheChatOfTheEventWithReplyAndMentions() throws Exception {
    JsonNode r =
        result(
            NODE,
            send(
                "text",
                "replyTo",
                "{{payload.payload.id}}",
                "mentions",
                List.of("628333", "{{payload.list}}")),
            EVENT.replace("\"text\":", "\"list\":[\"628444\",\"@everyone\"],\"text\":"));
    assertThat(r.path("message_id").asString()).isEqualTo("3EB0NEW");
    var s = gowa.last();
    assertThat(s.method() + " " + s.path()).isEqualTo("POST /send/message");
    assertThat(s.header("content-type")).isEqualTo("application/json");
    assertThat(s.body().toString())
        .isEqualTo(
            "{\"phone\":\"628222@s.whatsapp.net\",\"message\":\"hello there\","
                + "\"reply_message_id\":\"3EB0AA\",\"mentions\":[\"628333\",\"628444\",\"@everyone\"]}");
  }

  @Test
  void anEmptyTextIsAnErrorAndSendsNothing() {
    assertThat(error(NODE, send("text", "text", "  "), TestMessage.of(EVENT)))
        .isEqualTo("There is no text");
    assertThat(gowa.seen).isEmpty();
  }

  @Test
  void imageFromAnAttachmentIsAMultipartUpload() throws Exception {
    Message out =
        run(
            NODE,
            send(
                "image",
                "attachment",
                "photo.png",
                "caption",
                "Look {{payload.payload.body}}",
                "viewOnce",
                true,
                "replyTo",
                "3EB0AA",
                "mentions",
                List.of("628333")),
            withPhoto());
    assertThat(out.payload().path("message_id").asString()).isEqualTo("3EB0NEW");
    var s = gowa.last();
    assertThat(s.path()).isEqualTo("/send/image");
    assertThat(s.fields())
        .containsExactly(
            Map.entry("phone", "628222@s.whatsapp.net"),
            Map.entry("caption", "Look hi"),
            Map.entry("mentions", "628333"),
            Map.entry("view_once", "true"),
            Map.entry("reply_message_id", "3EB0AA"));
    var file = s.file("image");
    assertThat(file.filename()).isEqualTo("photo.png");
    assertThat(file.contentType()).isEqualTo("image/png");
    assertThat(file.data()).isEqualTo(PNG);
  }

  @Test
  void eachMediaOperationUsesItsOwnFieldNames() throws Exception {
    for (String op : List.of("file", "video", "audio", "sticker")) {
      run(NODE, send(op, "attachment", "photo.png", "voiceNote", true), withPhoto());
      var s = gowa.last();
      assertThat(s.path()).isEqualTo("/send/" + op);
      assertThat(s.file(op).data()).as(op).isEqualTo(PNG);
      assertThat(s.fields().containsKey("ptt")).as(op).isEqualTo(op.equals("audio"));
      assertThat(s.fields()).as(op).doesNotContainKey("view_once");
    }
  }

  @Test
  void mediaFromAUrlIsSentAsTheUrlField() throws Exception {
    run(NODE, send("video", "url", "https://cdn.example/v.mp4", "viewOnce", false), withPhoto());
    var s = gowa.last();
    assertThat(s.path()).isEqualTo("/send/video");
    assertThat(s.fields())
        .containsExactly(
            Map.entry("phone", "628222@s.whatsapp.net"),
            Map.entry("video_url", "https://cdn.example/v.mp4"));
    assertThat(s.parts()).allMatch(p -> p.filename() == null);
  }

  @Test
  void mediaNeedsExactlyOneSourceAndAnAttachmentThatExists() {
    assertThat(error(NODE, send("image"), withPhoto()))
        .isEqualTo("Give an attachment or a URL for the image");
    assertThat(
            error(NODE, send("image", "attachment", "photo.png", "url", "http://x/y"), withPhoto()))
        .isEqualTo("Give an attachment or a URL for the image, not both");
    assertThat(error(NODE, send("file", "attachment", "nope.pdf"), withPhoto()))
        .isEqualTo("The Modcron message has no attachment named nope.pdf");
    assertThat(gowa.seen).isEmpty();
  }

  @Test
  void contactLocationLinkPollAndTyping() throws Exception {
    Message in = TestMessage.of(EVENT);
    run(NODE, send("contact", "contactName", "Aldi", "contactPhone", "62899"), in);
    assertThat(gowa.last().path()).isEqualTo("/send/contact");
    assertThat(gowa.last().body().toString())
        .isEqualTo(
            "{\"phone\":\"628222@s.whatsapp.net\",\"contact_name\":\"Aldi\",\"contact_phone\":\"62899\"}");

    run(NODE, send("location", "latitude", "-7.797068", "longitude", "110.370529"), in);
    assertThat(gowa.last().path()).isEqualTo("/send/location");
    assertThat(gowa.last().body().path("latitude").asString()).isEqualTo("-7.797068");
    assertThat(gowa.last().body().path("longitude").asString()).isEqualTo("110.370529");

    run(NODE, send("link", "link", "https://modcron.com", "caption", "Ours"), in);
    assertThat(gowa.last().path()).isEqualTo("/send/link");
    assertThat(gowa.last().body().toString())
        .isEqualTo(
            "{\"phone\":\"628222@s.whatsapp.net\",\"link\":\"https://modcron.com\",\"caption\":\"Ours\"}");

    run(
        NODE,
        send(
            "poll",
            "question",
            "Lunch?",
            "options",
            List.of("Soup", "Salad", "Pie"),
            "maxAnswers",
            2),
        in);
    assertThat(gowa.last().path()).isEqualTo("/send/poll");
    assertThat(gowa.last().body().toString())
        .isEqualTo(
            "{\"phone\":\"628222@s.whatsapp.net\",\"question\":\"Lunch?\","
                + "\"options\":[\"Soup\",\"Salad\",\"Pie\"],\"max_answer\":2}");

    run(NODE, send("typing", "typing", "stop"), in);
    assertThat(gowa.last().path()).isEqualTo("/send/chat-presence");
    assertThat(gowa.last().body().toString())
        .isEqualTo("{\"phone\":\"628222@s.whatsapp.net\",\"action\":\"stop\"}");
  }

  @Test
  void badInputsForTheJsonOperations() {
    Message in = TestMessage.of(EVENT);
    assertThat(error(NODE, send("location", "latitude", "north", "longitude", "1"), in))
        .isEqualTo("The latitude is not a number: north");
    assertThat(error(NODE, send("poll", "question", "Q", "options", List.of("one")), in))
        .isEqualTo("A poll needs at least two options");
    assertThat(error(NODE, send("contact", "contactName", "A"), in))
        .isEqualTo("There is no contact phone");
    assertThat(error(NODE, send("text", "chat", "{{payload.nothing}}"), in))
        .isEqualTo("There is no chat");
    assertThat(gowa.seen).isEmpty();
  }

  @Test
  void gowaErrorsGoToTheErrorOutput() throws Exception {
    freshFake();
    gowa.on("POST", "/send/message", Reply.error(400, "400", "phone cannot be blank"));
    assertThat(error(NODE, send("text"), TestMessage.of(EVENT)))
        .isEqualTo("GOWA answered 400 400: phone cannot be blank");
  }

  @Test
  void theResultGoesToTheResultPath() throws Exception {
    JsonNode p = result(NODE, send("text", "resultPath", "payload.sent"), EVENT);
    assertThat(p.path("sent").path("message_id").asString()).isEqualTo("3EB0NEW");
    assertThat(p.path("payload").path("id").asString()).isEqualTo("3EB0AA");
  }

  @Test
  void validates() {
    var d = TestHost.draft(false, false, Set.of());
    assertThat(NODE.validate(send("text"), d)).isEmpty();
    assertThat(fields(NODE.validate(send("image"), d))).containsExactly("attachment");
    assertThat(fields(NODE.validate(send("image", "attachment", "a", "url", "b"), d)))
        .containsExactly("url");
    assertThat(fields(NODE.validate(send("poll"), d))).containsExactly("question", "options");
    assertThat(fields(NODE.validate(send("text", "chat", "", "resultPath", "tags"), d)))
        .containsExactly("chat", "resultPath");
    assertThat(fields(NODE.validate(send("nope"), d))).containsExactly("operation");
    assertThat(fields(NODE.validate(send("text", "text", "{{payload.}}"), d)))
        .containsExactly("text");
  }

  static List<String> fields(List<Problem> problems) {
    return problems.stream().map(Problem::field).toList();
  }

  static String utf8(byte[] b) {
    return new String(b, StandardCharsets.UTF_8);
  }
}
