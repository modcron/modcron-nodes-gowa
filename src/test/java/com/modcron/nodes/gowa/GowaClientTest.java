// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.nodes.gowa.FakeGowa.Reply;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The client, through the simplest node that uses it (WhatsApp Users, my-privacy). */
class GowaClientTest extends GowaTestBase {
  static final WhatsappUsers NODE = new WhatsappUsers();

  static WhatsappUsers.Config privacy(Map<String, ?> more) {
    var m = new java.util.HashMap<String, Object>(more);
    m.put("operation", "my-privacy");
    return config(WhatsappUsers.Config.class, m);
  }

  @Test
  void sendsBasicAuthAndTheServiceDeviceAndReturnsResults() throws Exception {
    gowa.on("GET", "/user/my/privacy", Reply.results("{\"last_seen\":\"contacts\"}"));
    JsonNode r = result(NODE, privacy(Map.of()), "{}");
    assertThat(r.path("last_seen").asString()).isEqualTo("contacts");
    var seen = gowa.last();
    assertThat(seen.header("authorization")).isEqualTo(BASIC);
    assertThat(seen.header("x-device-id")).isEqualTo("dev-1");
  }

  @Test
  void theNodeDeviceOverridesTheServiceDeviceAndMayUseTemplates() throws Exception {
    gowa.any("{}");
    result(NODE, privacy(Map.of("device", "{{payload.session}}")), "{\"session\":\"dev-2\"}");
    assertThat(gowa.last().header("x-device-id")).isEqualTo("dev-2");
  }

  @Test
  void noUserNoPasswordAndNoDeviceSendNoHeaders() throws Exception {
    service = new GowaService(gowa.base(), "", null, null, false);
    gowa.any("{}");
    result(NODE, privacy(Map.of()), "{}");
    assertThat(gowa.last().headers()).doesNotContainKeys("authorization", "x-device-id");
  }

  @Test
  void anEmptyUserSendsNoAuthorizationEvenWithAPassword() throws Exception {
    service = new GowaService(gowa.base(), " ", PASSWORD, null, false);
    gowa.any("{}");
    result(NODE, privacy(Map.of()), "{}");
    assertThat(gowa.last().headers()).doesNotContainKey("authorization");
  }

  @Test
  void aBasePathIsKept() throws Exception {
    service = new GowaService(gowa.base() + "/gowa/", USER, PASSWORD, null, false);
    gowa.any("{}");
    result(NODE, privacy(Map.of()), "{}");
    assertThat(gowa.last().path()).isEqualTo("/gowa/user/my/privacy");
  }

  @Test
  void anEnvelopeWithoutResultsGivesOkAndGowasMessage() throws Exception {
    gowa.on(
        "GET",
        "/user/my/privacy",
        Reply.json(200, "{\"code\":\"SUCCESS\",\"message\":\"done\",\"results\":null}"));
    JsonNode r = result(NODE, privacy(Map.of()), "{}");
    assertThat(r.toString()).isEqualTo("{\"ok\":true,\"message\":\"done\"}");
  }

  @Test
  void errorsNameStatusCodeAndMessage() {
    gowa.on(
        "GET", "/user/my/privacy", Reply.error(500, "INTERNAL_SERVER_ERROR", "you are not login"));
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .isEqualTo("GOWA answered 500 INTERNAL_SERVER_ERROR: you are not login");
  }

  @Test
  void aNumericCodeAndANonJsonErrorAreDescribedToo() throws Exception {
    gowa.on(
        "GET",
        "/user/my/privacy",
        Reply.json(400, "{\"code\":400,\"message\":\"field cannot be blank\"}"));
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .isEqualTo("GOWA answered 400 400: field cannot be blank");
    freshFake();
    gowa.on("GET", "/user/my/privacy", new Reply(500, "upstream\n broke".getBytes(), Map.of()));
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .isEqualTo("GOWA answered 500: upstream broke");
  }

  @Test
  void retriesThrottledCallsWithBackOff() throws Exception {
    AtomicInteger n = new AtomicInteger();
    gowa.on(
        "GET",
        "/user/my/privacy",
        s ->
            n.incrementAndGet() < 3
                ? Reply.error(503, "UNAVAILABLE", "busy")
                : Reply.results("{}"));
    result(NODE, privacy(Map.of()), "{}");
    assertThat(n.get()).isEqualTo(3);
    assertThat(sleeps).containsExactly(1000L, 2000L);
  }

  @Test
  void theBackOffWaitsWithHostSleepSoAResetCanEndIt() throws Exception {
    GowaClients.sleeper = null; // the real default: wait through the host
    AtomicInteger n = new AtomicInteger();
    gowa.on(
        "GET",
        "/user/my/privacy",
        s ->
            n.incrementAndGet() < 3
                ? Reply.error(503, "UNAVAILABLE", "busy")
                : Reply.results("{}"));
    var host = host(privacy(Map.of()));
    NODE.onMessage(TestMessage.of("{}"), host);
    assertThat(host.sleeps)
        .containsExactly(java.time.Duration.ofMillis(1000), java.time.Duration.ofMillis(2000));
  }

  @Test
  void retryAfterIsHonouredAndCappedAtAMinute() throws Exception {
    AtomicInteger n = new AtomicInteger();
    gowa.on(
        "GET",
        "/user/my/privacy",
        s ->
            switch (n.incrementAndGet()) {
              case 1 -> Reply.error(429, "TOO_MANY", "slow down").with("Retry-After", "7");
              case 2 -> Reply.error(429, "TOO_MANY", "slow down").with("Retry-After", "600");
              default -> Reply.results("{}");
            });
    result(NODE, privacy(Map.of()), "{}");
    assertThat(sleeps).containsExactly(7000L, 60000L);
  }

  @Test
  void givesUpAfterFiveTriesAndDoesNotRetryOtherErrors() throws Exception {
    gowa.on("GET", "/user/my/privacy", Reply.error(502, "BAD_GATEWAY", "down"));
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .isEqualTo("GOWA answered 502 BAD_GATEWAY: down");
    assertThat(gowa.seen).hasSize(5);
    assertThat(sleeps).containsExactly(1000L, 2000L, 4000L, 8000L);

    freshFake();
    gowa.on("GET", "/user/my/privacy", Reply.error(500, "X", "no"));
    error(NODE, privacy(Map.of()), TestMessage.of("{}"));
    assertThat(gowa.seen).hasSize(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void answersAreCapped() {
    gowa.on(
        "GET",
        "/user/my/privacy",
        Reply.bytes("application/json", new byte[(int) GowaClient.MAX_ANSWER_BYTES + 1]));
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .isEqualTo("GOWA's answer is larger than 10 MB");
  }

  @Test
  void anAnswerThatIsNotJsonIsAnError() {
    gowa.on("GET", "/user/my/privacy", Reply.bytes("text/html", "<html>".getBytes()));
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .isEqualTo("GOWA's answer is not JSON");
  }

  @Test
  void theWaitIsOneTwoFourSecondsUpToAMinute() {
    assertThat(GowaClient.waitMillis(null, 1)).isEqualTo(1000);
    assertThat(GowaClient.waitMillis(null, 3)).isEqualTo(4000);
    assertThat(GowaClient.waitMillis(null, 9)).isEqualTo(60000);
    assertThat(GowaClient.waitMillis(" 3 ", 1)).isEqualTo(3000);
    assertThat(GowaClient.waitMillis("Wed, 21 Oct 2015 07:28:00 GMT", 2)).isEqualTo(2000);
  }

  @Test
  void badServicesAreErrors() {
    service = new GowaService("ftp://x", USER, PASSWORD, null, false);
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}"))).contains("http://");
    service = new GowaService("http://admin:" + PASSWORD + "@127.0.0.1:1", null, null, null, false);
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .contains("own fields")
        .doesNotContain(PASSWORD);
    service = new GowaService("http://127.0.0.1:1", USER, PASSWORD, null, false);
    assertThat(error(NODE, privacy(Map.of()), TestMessage.of("{}")))
        .startsWith("The call to GOWA failed")
        .doesNotContain(PASSWORD);
    assertThat(error(NODE, privacy(Map.of("service", "")), TestMessage.of("{}")))
        .isEqualTo("No GOWA service is chosen");
  }

  @Test
  void onlyACallThatIsSafeToRepeatIsRepeatedAfterA5xx() {
    for (String m : new String[] {"GET", "HEAD", "PUT", "DELETE"}) {
      for (int status : new int[] {502, 503, 504}) {
        assertThat(GowaClient.retryable(m, status)).as(m + " " + status).isTrue();
      }
      assertThat(GowaClient.retryable(m, 500)).isFalse();
    }
    for (String m : new String[] {"POST", "PATCH"}) {
      for (int status : new int[] {500, 502, 503, 504}) {
        assertThat(GowaClient.retryable(m, status)).as(m + " " + status).isFalse();
      }
    }
    for (String m : new String[] {"GET", "POST", "PATCH", "PUT", "DELETE"}) {
      assertThat(GowaClient.retryable(m, 429)).as(m + " 429").isTrue();
    }
  }
}
