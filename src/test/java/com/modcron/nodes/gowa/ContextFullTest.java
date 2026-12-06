// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Context;
import com.modcron.node.ContextFull;
import com.modcron.node.HttpReply;
import com.modcron.testing.NodeHarness;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * A refused context write (ContextFull) in WhatsApp In: the replay memory cannot be
 * written, but the event is still sent on (WhatsApp traffic is never blocked), the node's alarm
 * says so, and a replay while the node runs is still dropped. The harness's engine has a tiny share
 * (contextBytes); a ballast key fills it.
 */
class ContextFullTest {
  static final Duration WAIT = Duration.ofSeconds(10);

  static JsonNode text(int chars) {
    return tools.jackson.databind.node.JsonNodeFactory.instance.stringNode("x".repeat(chars));
  }

  /** Fills the node's context to the brim: after this, any growth is refused. */
  static void fill(NodeHarness h) {
    var ops = h.engine().operate();
    int lo = 0;
    int hi = 1 << 20;
    while (lo < hi) {
      int mid = (lo + hi + 1) / 2;
      try {
        ops.setContext("test", Context.Level.NODE, NodeHarness.NODE_ID, "ballast", text(mid));
        lo = mid;
      } catch (ContextFull e) {
        hi = mid - 1;
      }
    }
  }

  static String message(String id) {
    return WhatsappInTest.MESSAGE.replace("3EB0AA", id);
  }

  HttpReply post(NodeHarness h, String body) throws Exception {
    return h.http(
        "POST",
        WhatsappInTest.PATH,
        Map.of("X-Hub-Signature-256", WhatsappInTest.sign(body, WhatsappInTest.SECRET)),
        body.getBytes(StandardCharsets.UTF_8),
        WAIT);
  }

  @Test
  void anEventIsSentOnWhenTheReplayMemoryIsRefusedAndTheAlarmSaysSo() throws Exception {
    try (NodeHarness h =
        NodeHarness.of(WhatsappIn.class)
            .config(Map.of("path", WhatsappInTest.PATH, "secret", "gowa-webhook"))
            .secret("gowa-webhook", WhatsappInTest.SECRET)
            .contextBytes(64 * 1024)
            .start()) {
      long until = System.nanoTime() + WAIT.toNanos();
      while (h.http("POST", WhatsappInTest.PATH, Map.of(), new byte[0], WAIT).status() == 404) {
        if (System.nanoTime() > until) {
          throw new AssertionError("The trigger never listened");
        }
        Thread.onSpinWait();
      }
      assertThat(post(h, message("A1")).status()).isEqualTo(200);
      assertThat(h.next("out").payload().path("payload").path("id").asString()).isEqualTo("A1");
      assertThat(h.alarm()).as("room: nothing to say").isNull();

      fill(h);
      assertThat(post(h, message("A2")).status()).isEqualTo(200);
      assertThat(h.next("out").payload().path("payload").path("id").asString())
          .as("sent on, not blocked")
          .isEqualTo("A2");
      assertThat(h.alarm()).isNotNull();
      assertThat(h.alarm().text()).containsIgnoringCase("replay memory not stored");
      assertThat(h.alarm().text()).containsIgnoringCase("context is full");
      assertThat(h.logLines().stream().filter(l -> l.text().contains("Replay memory not stored")))
          .as("a warn line")
          .isNotEmpty();

      // GOWA delivers it again: still dropped (from memory); a new one goes on.
      assertThat(post(h, message("A2")).status()).isEqualTo(200);
      h.expectNothing(Duration.ofMillis(200));
      assertThat(post(h, message("A3")).status()).isEqualTo(200);
      assertThat(h.next("out").payload().path("payload").path("id").asString()).isEqualTo("A3");
      long warnLines =
          h.logLines().stream()
              .filter(l -> l.text().startsWith("Replay memory not stored"))
              .count();
      assertThat(warnLines).as("the warn line is rate-limited").isEqualTo(1);

      // Room again: the next event is remembered and the alarm ends.
      h.engine()
          .operate()
          .deleteContext("test", Context.Level.NODE, NodeHarness.NODE_ID, "ballast");
      assertThat(post(h, message("A4")).status()).isEqualTo(200);
      assertThat(h.next("out").payload().path("payload").path("id").asString()).isEqualTo("A4");
      assertThat(h.alarm()).isNull();
      assertThat(post(h, message("A4")).status()).isEqualTo(200);
      h.expectNothing(Duration.ofMillis(200)); // remembered in the context now
      // What was sent while it was refused is written on recovery: its replay is dropped too.
      assertThat(post(h, message("A2")).status()).isEqualTo(200);
      assertThat(post(h, message("A3")).status()).isEqualTo(200);
      h.expectNothing(Duration.ofMillis(200));
    }
  }
}
