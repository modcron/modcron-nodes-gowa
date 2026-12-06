// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.modcron.node.Configs;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.ProcessNode;
import com.modcron.node.Severity;
import com.modcron.testing.NodeHarness;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import tools.jackson.databind.JsonNode;

/** A fake GOWA server on a local port for each test, and helpers to run a node against it. */
abstract class GowaTestBase {
  static final String USER = "admin";
  static final String PASSWORD = "pa55-Wörd-7f3a9c";
  static final String BASIC =
      "Basic "
          + java.util.Base64.getEncoder()
              .encodeToString(
                  (USER + ":" + PASSWORD).getBytes(java.nio.charset.StandardCharsets.UTF_8));

  FakeGowa gowa;
  final List<Long> sleeps = new CopyOnWriteArrayList<>();
  GowaService service;

  @BeforeEach
  void startFake() throws Exception {
    gowa = new FakeGowa();
    service = new GowaService(gowa.base(), USER, PASSWORD, "dev-1", false);
    GowaClients.sleeper = sleeps::add;
  }

  /** A new fake GOWA with no routes and no requests seen; the service points at it. */
  void freshFake() throws Exception {
    gowa.close();
    gowa = new FakeGowa();
    service = new GowaService(gowa.base(), USER, PASSWORD, null, false);
    sleeps.clear();
  }

  @AfterEach
  void stopFake() {
    gowa.close();
    GowaClients.sleeper = null;
  }

  <C extends Record> TestHost<C> host(C c) {
    var h = new TestHost<>(c);
    h.services.put("gowa", service);
    h.recordFailures = true;
    return h;
  }

  /** A config from named values, the rest at their defaults; service is "gowa". */
  static <C extends Record> C config(Class<C> type, Map<String, ?> values) {
    var all = new java.util.LinkedHashMap<String, Object>(values);
    all.putIfAbsent("service", "gowa");
    return Configs.build(type, all);
  }

  /**
   * Runs a processing node on a message and returns the message it sent on. In a real engine
   * through {@link NodeHarness}, with the service given as on a server; a message with attachments
   * (which the harness cannot send) goes through the hand-made {@link TestHost} instead.
   */
  <C extends Record> Message run(ProcessNode<C> node, C config, Message in) throws Exception {
    if (!in.attachments().isEmpty()) {
      var outputs = node.onMessage(in, host(config));
      return outputs.emissions().getFirst().message();
    }
    Message out = harness(node, config, in, "out");
    if (out.error() != null) {
      throw new NodeError(out.error().what());
    }
    return out;
  }

  <C extends Record> JsonNode result(ProcessNode<C> node, C config, String payload)
      throws Exception {
    return run(node, config, TestMessage.of(payload)).payload();
  }

  /**
   * The error text a run ends with: the error record from a real engine (and not a crash). A
   * message with attachments, or a config the draft check refuses (a runtime guard for a value that
   * only a {{path}} can leave empty), runs through the {@link TestHost} instead.
   */
  <C extends Record> String error(ProcessNode<C> node, C config, Message in) {
    boolean draftRefuses =
        node.validate(config, TestHost.draft(false, false, Set.of())).stream()
            .anyMatch(p -> p.severity() == Severity.ERROR);
    if (!in.attachments().isEmpty() || draftRefuses) {
      NodeError e = catchThrowableOfType(NodeError.class, () -> node.onMessage(in, host(config)));
      assertThat(e).as("a NodeError").isNotNull();
      return e.getMessage();
    }
    Message m = harness(node, config, in, "error");
    assertThat(m.error()).as("an error record").isNotNull();
    assertThat(m.error().crash()).as("not a crash: " + m.error().what()).isFalse();
    return m.error().what();
  }

  /**
   * One message through the node in a real engine; the first message that left by either output.
   */
  private <C extends Record> Message harness(
      ProcessNode<C> node, C config, Message in, String expected) {
    try (NodeHarness h =
        NodeHarness.of(node.getClass()).service("gowa", service).config(config).start()) {
      h.send(in.payload(), in.tags(), in.priority());
      // Wait for the message to reach either output (handled is counted before it arrives).
      Message m = null;
      long until = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
      while (m == null && System.nanoTime() < until) {
        m = h.poll("out", java.time.Duration.ofMillis(20));
        if (m == null) {
          m = h.poll("error", java.time.Duration.ofMillis(20));
        }
      }
      assertThat(m).as("a message left the node within 10 s").isNotNull();
      h.expectNothing(java.time.Duration.ofMillis(20));
      if (expected.equals("out") && m.error() != null && m.error().crash()) {
        throw new AssertionError("The node crashed: " + m.error().what());
      }
      return m;
    }
  }

  /** The payload WhatsApp In puts on a Modcron message: GOWA's event for a WhatsApp message. */
  static final String EVENT =
      "{\"event\":\"message\",\"device_id\":\"628111@s.whatsapp.net\",\"session_id\":\"dev-1\","
          + "\"payload\":{\"id\":\"3EB0AA\",\"chat_id\":\"628222@s.whatsapp.net\","
          + "\"from\":\"628222@s.whatsapp.net\",\"is_from_me\":false,\"body\":\"hi\"},"
          + "\"text\":\"hello there\"}";
}
