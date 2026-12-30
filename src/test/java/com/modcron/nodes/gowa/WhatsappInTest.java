// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.HttpReply;
import com.modcron.node.HttpRequest;
import com.modcron.node.Message;
import com.modcron.node.Severity;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WhatsappInTest {
  static final String SECRET = "whsec-0d9f8e7c6b5a";
  static final String PATH = "/whatsapp/gowa-1";
  static final String MESSAGE =
      "{\"event\":\"message\",\"device_id\":\"628111@s.whatsapp.net\",\"session_id\":\"dev-1\","
          + "\"payload\":{\"id\":\"3EB0AA\",\"chat_id\":\"628222@s.whatsapp.net\","
          + "\"from\":\"628222@s.whatsapp.net\",\"is_from_me\":false,\"body\":\"hi\"}}";
  static final Duration WAIT = Duration.ofSeconds(10);

  NodeHarness h;

  @AfterEach
  void close() {
    if (h != null) {
      h.close();
    }
  }

  NodeHarness start(Map<String, Object> more) {
    var config = new java.util.HashMap<String, Object>();
    config.put("path", PATH);
    config.put("secret", "gowa-webhook");
    config.putAll(more);
    h = NodeHarness.of(WhatsappIn.class).config(config).secret("gowa-webhook", SECRET).start();
    // The harness can return before the trigger has registered its path: wait until it answers.
    long until = System.nanoTime() + WAIT.toNanos();
    while (h.http("POST", PATH, Map.of(), new byte[0], WAIT).status() == 404) {
      if (System.nanoTime() > until) {
        throw new AssertionError("The trigger never listened on " + PATH);
      }
      Thread.onSpinWait();
    }
    return h;
  }

  static String sign(String body, String secret) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
  }

  HttpReply post(String body, Map<String, String> headers) {
    return h.http("POST", PATH, headers, body.getBytes(StandardCharsets.UTF_8), WAIT);
  }

  HttpReply postSigned(String body) throws Exception {
    return post(body, Map.of("X-Hub-Signature-256", sign(body, SECRET)));
  }

  static String text(HttpReply r) {
    return new String(r.body(), StandardCharsets.UTF_8);
  }

  @Test
  void aSignedWhatsappMessageIsSentOnAsItArrivesTaggedWithTheEvent() throws Exception {
    start(Map.of());
    HttpReply r = postSigned(MESSAGE);
    assertThat(r.status()).isEqualTo(200);
    Message m = h.next("out");
    assertThat(m.payload()).isEqualTo(FakeGowa.J.readTree(MESSAGE));
    assertThat(m.tags()).containsExactly("message");
  }

  @Test
  void aWrongSignatureIsRefusedWith401() throws Exception {
    start(Map.of());
    assertThat(post(MESSAGE, Map.of("X-Hub-Signature-256", sign(MESSAGE, "other"))).status())
        .isEqualTo(401);
    assertThat(post(MESSAGE, Map.of("X-Hub-Signature-256", sign(MESSAGE + " ", SECRET))).status())
        .isEqualTo(401);
    assertThat(post(MESSAGE, Map.of("X-Hub-Signature-256", "sha256=zz")).status()).isEqualTo(401);
    assertThat(post(MESSAGE, Map.of("X-Hub-Signature-256", "sha256=")).status()).isEqualTo(401);
    assertThat(
            post(MESSAGE, Map.of("X-Hub-Signature-256", sign(MESSAGE, SECRET).substring(7)))
                .status())
        .as("no sha256= prefix")
        .isEqualTo(401);
    h.expectNothing(Duration.ofMillis(100));
  }

  /** A GOWA event whose payload is an array nested so that the whole body is this deep. */
  static String eventNested(int levels) {
    return "{\"event\":\"message\",\"payload\":"
        + "[".repeat(levels - 1)
        + "]".repeat(levels - 1)
        + "}";
  }

  @Test
  void aBodyNestedDeeperThanTwoHundredLevelsIsRefusedWith400() throws Exception {
    start(Map.of());
    assertThat(postSigned(eventNested(200)).status()).isEqualTo(200);
    h.next("out");
    HttpReply r = postSigned(eventNested(201));
    assertThat(r.status()).isEqualTo(400);
    assertThat(text(r)).contains("nested deeper than 200 levels");
    h.expectNothing(Duration.ofMillis(100));
  }

  @Test
  void callsRefusedForTheirSignatureAreWarnedAboutAtMostOnceAMinute() {
    TestHost<WhatsappIn.Config> host =
        new TestHost<>(
            GowaTestBase.config(
                WhatsappIn.Config.class, Map.of("path", PATH, "secret", "gowa-webhook")));
    host.secrets.put("gowa-webhook", SECRET);
    host.clock =
        java.time.Clock.fixed(
            java.time.Instant.parse("2026-01-01T00:00:00Z"), java.time.ZoneOffset.UTC);
    new WhatsappIn().start(host);
    TestHost.Reply reply = new TestHost.Reply();
    host.httpHandler.handle(request(MESSAGE, null), reply);
    host.httpHandler.handle(request(MESSAGE, "sha256=00ff"), new TestHost.Reply());
    host.advance(java.time.Duration.ofSeconds(59));
    host.httpHandler.handle(request(MESSAGE, null), new TestHost.Reply());

    assertThat(reply.answer.status()).isEqualTo(401);
    assertThat(host.logLines)
        .singleElement()
        .asString()
        .startsWith("warn: Refused a webhook call with a missing or wrong signature")
        .contains("gowa-webhook")
        .doesNotContain(SECRET)
        .doesNotContain("00ff")
        .doesNotContain("more refused");

    host.advance(java.time.Duration.ofSeconds(1));
    host.httpHandler.handle(request(MESSAGE, null), new TestHost.Reply());
    assertThat(host.logLines).hasSize(2);
    assertThat(host.logLines.getLast()).contains("2 more refused since the last such line");

    host.advance(java.time.Duration.ofHours(-1)); // a clock set back does not silence the warning
    host.httpHandler.handle(request(MESSAGE, null), new TestHost.Reply());
    assertThat(host.logLines).hasSize(3);
  }

  @Test
  void aMissingSignatureIsRefusedWith401() {
    start(Map.of());
    HttpReply r = post(MESSAGE, Map.of());
    assertThat(r.status()).isEqualTo(401);
    assertThat(post(MESSAGE, Map.of("X-Hub-Signature", "sha1=abc")).status()).isEqualTo(401);
    h.expectNothing(Duration.ofMillis(100));
  }

  @Test
  void theHeaderNameAndTheHexMayBeInAnyCase() throws Exception {
    start(Map.of());
    String sig = sign(MESSAGE, SECRET);
    assertThat(post(MESSAGE, Map.of("x-hub-signature-256", sig)).status()).isEqualTo(200);
    assertThat(post(MESSAGE, Map.of("X-HUB-SIGNATURE-256", sig)).status()).isEqualTo(200);
    assertThat(post(MESSAGE, Map.of("X-Hub-Signature-256", sig.toUpperCase())).status())
        .isEqualTo(200);
    h.next("out");
    h.expectNothing(Duration.ofMillis(100)); // the other two are the same event: a replay
  }

  @Test
  void signedComparesTheDigestBytes() throws Exception {
    byte[] body = MESSAGE.getBytes(StandardCharsets.UTF_8);
    String sig = sign(MESSAGE, SECRET);
    assertThat(WhatsappIn.signed(body, sig, SECRET)).isTrue();
    assertThat(WhatsappIn.signed(body, " " + sig + " ", SECRET)).isTrue();
    assertThat(WhatsappIn.signed(body, sig.substring(0, sig.length() - 2), SECRET)).isFalse();
    assertThat(WhatsappIn.signed(body, sig + "00", SECRET)).isFalse();
    assertThat(WhatsappIn.signed(body, null, SECRET)).isFalse();
    assertThat(WhatsappIn.signed(body, "sha1=" + sig.substring(7), SECRET)).isFalse();
  }

  @Test
  void otherEventsAreAnswered200AndDropped() throws Exception {
    start(Map.of());
    String ack = MESSAGE.replace("\"event\":\"message\"", "\"event\":\"message.ack\"");
    assertThat(postSigned(ack).status()).isEqualTo(200);
    h.expectNothing(Duration.ofMillis(100));
  }

  @Test
  void theEventListChoosesEventsInAnyCaseAndStarTakesAll() throws Exception {
    start(Map.of("events", List.of("Message.Reaction", "group.participants")));
    String reaction = MESSAGE.replace("\"event\":\"message\"", "\"event\":\"message.reaction\"");
    assertThat(postSigned(reaction).status()).isEqualTo(200);
    assertThat(h.next("out").tags()).containsExactly("message.reaction");
    assertThat(postSigned(MESSAGE).status()).isEqualTo(200);
    h.expectNothing(Duration.ofMillis(100));
    h.close();

    start(Map.of("events", List.of("*")));
    String ban =
        "{\"event\":\"device.temporary_ban\",\"device_id\":\"628111@s.whatsapp.net\","
            + "\"session_id\":\"dev-1\",\"payload\":{\"code\":101}}";
    assertThat(postSigned(ban).status()).isEqualTo(200);
    assertThat(h.next("out").tags()).containsExactly("device.temporary_ban");
  }

  @Test
  void myOwnWhatsappMessagesAreDroppedUnlessAskedFor() throws Exception {
    String mine = MESSAGE.replace("\"is_from_me\":false", "\"is_from_me\":true");
    start(Map.of());
    assertThat(postSigned(mine).status()).isEqualTo(200);
    h.expectNothing(Duration.ofMillis(100));
    h.close();

    start(Map.of("ignoreFromMe", false));
    assertThat(postSigned(mine).status()).isEqualTo(200);
    assertThat(h.next("out").payload().path("payload").path("is_from_me").asBoolean()).isTrue();
  }

  @Test
  void theDeviceFilterMatchesDeviceIdOrSessionId() throws Exception {
    start(Map.of("device", "dev-2"));
    assertThat(postSigned(MESSAGE).status()).isEqualTo(200);
    h.expectNothing(Duration.ofMillis(100));
    h.close();

    start(Map.of("device", "dev-1"));
    postSigned(MESSAGE);
    h.next("out");
    h.close();

    start(Map.of("device", "628111@s.whatsapp.net"));
    postSigned(MESSAGE);
    h.next("out");
  }

  @Test
  void bodiesThatAreNotAJsonObjectAre400() throws Exception {
    start(Map.of());
    assertThat(postSigned("not json").status()).isEqualTo(400);
    assertThat(postSigned("[1,2]").status()).isEqualTo(400);
    h.expectNothing(Duration.ofMillis(100));
  }

  @Test
  void anUnsetSecretRefusesEverythingWith401() throws Exception {
    h =
        NodeHarness.of(WhatsappIn.class)
            .config(Map.of("path", PATH, "secret", "gowa-webhook"))
            .start(); // no secret named gowa-webhook: the draft check only warns
    long until = System.nanoTime() + WAIT.toNanos();
    HttpReply r;
    while ((r = postSigned(MESSAGE)).status() == 404 && System.nanoTime() < until) {
      Thread.onSpinWait();
    }
    assertThat(r.status()).isEqualTo(401);
    h.expectNothing(Duration.ofMillis(100));
    assertThat(h.log()).anyMatch(l -> l.contains("gowa-webhook is not set"));
  }

  @Test
  void theSecretNeverAppearsInLogsRepliesOrPayloads() throws Exception {
    var node = new WhatsappIn();
    var host =
        new TestHost<>(
            new WhatsappIn.Config(null, PATH, "gowa-webhook", List.of("*"), true, null, null));
    host.secrets.put("gowa-webhook", SECRET);
    node.start(host);
    String withSecretName =
        MESSAGE.replace("\"hi\"", "\"" + "gowa-webhook" + "\"").replace("3EB0AA", "3EB0BB");
    for (String sig :
        new String[] {null, "sha256=00", sign(MESSAGE, SECRET), sign(withSecretName, SECRET)}) {
      for (String body : new String[] {MESSAGE, withSecretName, "x"}) {
        var reply = new TestHost.Reply();
        host.httpHandler.handle(request(body, sig), reply);
        assertThat(text(reply.answer)).doesNotContain(SECRET);
      }
    }
    assertThat(host.logLines).noneMatch(l -> l.contains(SECRET));
    for (Object[] e : host.emitted) {
      assertThat(((Message) e[1]).payload().toString()).doesNotContain(SECRET);
    }
    assertThat(host.emitted).hasSize(2);
  }

  @Test
  void aDisabledTriggerAnswers503AndStopClosesTheListener() throws Exception {
    var node = new WhatsappIn();
    var host =
        new TestHost<>(
            new WhatsappIn.Config("public", PATH, "gowa-webhook", null, null, null, null));
    host.secrets.put("gowa-webhook", SECRET);
    node.start(host);
    assertThat(host.listenerName).isEqualTo("public");
    assertThat(host.listenMethod).isEqualTo("POST");
    assertThat(host.listenPath).isEqualTo(PATH);
    host.disabled = true;
    var reply = new TestHost.Reply();
    host.httpHandler.handle(request(MESSAGE, sign(MESSAGE, SECRET)), reply);
    assertThat(reply.answer.status()).isEqualTo(503);
    node.stop(host);
    assertThat(host.registrationClosed).isTrue();
  }

  @Test
  void aBackedUpFlowAnswersFlowBusyAndTheEventIsNotRememberedAsSeen() throws Exception {
    var node = new WhatsappIn();
    var host =
        new TestHost<>(
            new WhatsappIn.Config("public", PATH, "gowa-webhook", null, null, null, null));
    host.secrets.put("gowa-webhook", SECRET);
    node.start(host);
    host.emitRefusal =
        new com.modcron.node.Overloaded(
            "WhatsApp In: the inbox of gate is closed for want of memory; try again later");
    var reply = new TestHost.Reply();
    host.httpHandler.handle(request(MESSAGE, sign(MESSAGE, SECRET)), reply);
    assertThat(reply.answer.status()).isEqualTo(503);
    assertThat(reply.answer.headers()).containsEntry("Retry-After", "5");
    assertThat(text(reply.answer)).contains("\"code\":\"flow-busy\"").doesNotContain("gate");
    assertThat(host.logLines).anyMatch(l -> l.startsWith("warn: ") && l.contains("inbox of gate"));
    // GOWA sends it again once the flow takes messages: it is not dropped as a duplicate
    host.emitRefusal = null;
    var again = new TestHost.Reply();
    host.httpHandler.handle(request(MESSAGE, sign(MESSAGE, SECRET)), again);
    assertThat(text(again.answer)).isEqualTo("ok");
    assertThat(host.emitted).hasSize(1);
    // a disabled trigger keeps its own answer
    host.disabled = true;
    String other = MESSAGE.replace("3EB0AA", "3EB0AB");
    var off = new TestHost.Reply();
    host.httpHandler.handle(request(other, sign(other, SECRET)), off);
    assertThat(off.answer.status()).isEqualTo(503);
    assertThat(text(off.answer)).isEqualTo("this trigger is disabled");
    assertThat(off.answer.headers()).doesNotContainKey("Retry-After");
    node.stop(host);
  }

  @Test
  void validates() {
    var node = new WhatsappIn();
    var d = TestHost.draft(false, false, Set.of("gowa-webhook"));
    assertThat(
            node.validate(
                new WhatsappIn.Config(null, PATH, "gowa-webhook", null, null, null, null), d))
        .isEmpty();
    assertThat(node.validate(new WhatsappIn.Config(null, "x", "", null, null, null, null), d))
        .extracting("field")
        .containsExactly("path", "secret");
    assertThat(node.validate(new WhatsappIn.Config(null, PATH, "other", null, null, null, null), d))
        .extracting("severity")
        .containsExactly(Severity.WARNING);
  }

  @Test
  void theDraftCheckRefusesANodeWithoutASecret() {
    try {
      NodeHarness.of(WhatsappIn.class).config(Map.of("path", PATH)).start().close();
      throw new AssertionError("started without a secret");
    } catch (IllegalStateException e) {
      assertThat(e.getMessage()).contains("secret");
    }
  }

  static HttpRequest request(String body, String signature) {
    Map<String, List<String>> headers =
        signature == null ? Map.of() : Map.of("x-hub-signature-256", List.of(signature));
    return new HttpRequest(
        "POST", PATH, Map.of(), headers, "application/json", body.getBytes(StandardCharsets.UTF_8));
  }

  // --- replays: the signature covers only the body ---

  static String message(String id, String extra) {
    return "{\"event\":\"message\",\"device_id\":\"628111@s.whatsapp.net\",\"session_id\":\"dev-1\","
        + extra
        + "\"payload\":{\"id\":\""
        + id
        + "\",\"chat_id\":\"628222@s.whatsapp.net\",\"from\":\"628222@s.whatsapp.net\","
        + "\"is_from_me\":false,\"body\":\"hi\"}}";
  }

  TestHost.Reply send(TestHost<WhatsappIn.Config> host, String body) throws Exception {
    var reply = new TestHost.Reply();
    host.httpHandler.handle(request(body, sign(body, SECRET)), reply);
    return reply;
  }

  TestHost<WhatsappIn.Config> hostFor() {
    return hostFor(null);
  }

  TestHost<WhatsappIn.Config> hostFor(Integer maxAgeHours) {
    var node = new WhatsappIn();
    var host =
        new TestHost<>(
            new WhatsappIn.Config(
                null, PATH, "gowa-webhook", List.of("*"), true, null, maxAgeHours));
    host.secrets.put("gowa-webhook", SECRET);
    node.start(host);
    return host;
  }

  @Test
  void aReplayedSignedEventIsAnsweredOkAndNotSentOnAgain() throws Exception {
    start(Map.of());
    for (int i = 0; i < 5; i++) {
      HttpReply r = postSigned(MESSAGE);
      assertThat(r.status()).isEqualTo(200);
      assertThat(text(r)).isEqualTo(i == 0 ? "ok" : "duplicate");
    }
    h.next("out");
    h.expectNothing(Duration.ofMillis(200));
    // A different message is not a replay.
    assertThat(postSigned(message("3EB0CC", "")).status()).isEqualTo(200);
    h.next("out");
  }

  @Test
  void aMessageIsKnownByItsIdAndOtherEventsByTheirWholeBody() throws Exception {
    var host = hostFor();
    send(host, message("A1", ""));
    // The same message id and device resent with other bytes: still the same message.
    assertThat(text(send(host, message("A1", "\"x\":1,").replace("{\"event", "{\"event")).answer))
        .isEqualTo("duplicate");
    // Receipts repeat a message id with other contents: each different body is its own event.
    String r1 =
        "{\"event\":\"message.ack\",\"payload\":{\"id\":\"A1\",\"receipt_type\":\"delivered\"}}";
    String r2 = "{\"event\":\"message.ack\",\"payload\":{\"id\":\"A1\",\"receipt_type\":\"read\"}}";
    assertThat(text(send(host, r1).answer)).isEqualTo("ok");
    assertThat(text(send(host, r2).answer)).isEqualTo("ok");
    assertThat(text(send(host, r2).answer)).isEqualTo("duplicate");
    assertThat(host.emitted).hasSize(3);
  }

  @Test
  void onlyTheLastThousandEventsAreRemembered() throws Exception {
    var host = hostFor();
    for (int i = 0; i < 1005; i++) {
      assertThat(text(send(host, message("id" + i, "")).answer)).isEqualTo("ok");
    }
    assertThat(host.contexts.get(com.modcron.node.Context.Level.NODE).get("seen").size())
        .isEqualTo(1000);
    // The newest are still known; the oldest five have been forgotten.
    assertThat(text(send(host, message("id1004", "")).answer)).isEqualTo("duplicate");
    assertThat(text(send(host, message("id5", "")).answer)).isEqualTo("duplicate");
    assertThat(text(send(host, message("id4", "")).answer)).isEqualTo("ok");
  }

  /** The backlog GOWA delivers after an outage must not be dropped. */
  @Test
  void byDefaultAnOldEventIsSentOn() throws Exception {
    var host = hostFor();
    long now = host.now().getEpochSecond();
    assertThat(text(send(host, message("Old", "\"timestamp\":" + (now - 3 * 86400) + ",")).answer))
        .isEqualTo("ok");
    assertThat(host.emitted).hasSize(1);
    assertThat(host.alarms).isEmpty();
  }

  @Test
  void withAnAgeSetAnOlderEventIsDroppedWithTheAlarmNamingIt() throws Exception {
    var host = hostFor(1);
    long now = host.now().getEpochSecond();
    // Seconds, milliseconds and an ISO string all count; a younger one and an unreadable one pass.
    assertThat(text(send(host, message("T1", "\"timestamp\":" + (now - 7200) + ",")).answer))
        .isEqualTo("too old");
    assertThat(host.alarm).startsWith("Dropped a 'message' event").contains("older than 1 hours");
    assertThat(host.logLines).anyMatch(l -> l.startsWith("warn: Dropped a 'message' event"));
    assertThat(text(send(host, message("T2", "\"timestamp\":" + (now - 7200) * 1000 + ",")).answer))
        .isEqualTo("too old");
    String old = host.now().minusSeconds(7200).toString();
    assertThat(text(send(host, message("T3", "\"timestamp\":\"" + old + "\",")).answer))
        .isEqualTo("too old");
    assertThat(host.alarms).hasSize(3);
    assertThat(text(send(host, message("T4", "\"timestamp\":" + (now - 600) + ",")).answer))
        .isEqualTo("ok");
    assertThat(host.alarm).isNull(); // an event sent on ends the alarm
    assertThat(text(send(host, message("T5", "\"timestamp\":\"nonsense\",")).answer))
        .isEqualTo("ok");
    assertThat(host.emitted).hasSize(2);
  }

  @Test
  void aTriggerThatWasDisabledDoesNotCountTheEventAsSeen() throws Exception {
    var host = hostFor();
    host.disabled = true;
    assertThat(send(host, MESSAGE).answer.status()).isEqualTo(503);
    host.disabled = false;
    assertThat(text(send(host, MESSAGE).answer)).isEqualTo("ok"); // GOWA's retry is not a replay
    assertThat(host.emitted).hasSize(1);
  }
}
