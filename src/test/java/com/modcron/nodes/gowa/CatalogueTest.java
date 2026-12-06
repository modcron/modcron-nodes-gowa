// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of every node type of this plugin. */
class CatalogueTest {
  static final List<Class<?>> TYPES =
      List.of(
          WhatsappSend.class,
          WhatsappMessage.class,
          WhatsappChats.class,
          WhatsappGroups.class,
          WhatsappUsers.class,
          WhatsappIn.class,
          GowaRequest.class);

  /**
   * A bare "message": not after WhatsApp or Modcron, and not part of a name such as chat-messages
   * or message.ack.
   */
  static final Pattern BARE_WHATSAPP_MESSAGE =
      Pattern.compile("(?i)(?<!whatsapp )(?<!modcron )(?<![-._])\\bmessages?\\b(?![-._])");

  @Test
  void everyNodeTypeIsDescribedAndEveryFieldHasHelp() {
    List<NodeTypeInfo> types = load();
    assertThat(types).hasSize(TYPES.size());
    for (NodeTypeInfo t : types) {
      assertThat(t.description()).as(t.id()).isNotBlank();
      assertThat(t.icon()).as(t.id()).isNotBlank();
      assertThat(t.fields()).as(t.id() + " fields").isNotEmpty();
      if (t.kind().equals("processing")) {
        assertThat(t.category()).as(t.id()).isEqualTo("whatsapp");
        assertThat(t.fields()).as(t.id()).anyMatch(f -> f.name().equals("service"));
        assertThat(t.fields()).as(t.id()).anyMatch(f -> f.name().equals("device"));
        var service = t.fields().stream().filter(f -> f.name().equals("service")).findFirst().get();
        assertThat(service.kind()).isEqualTo("service");
        assertThat(t.description())
            .as(t.id())
            .contains("error output")
            .contains("not safe to simulate");
      } else {
        assertThat(t.description())
            .as(t.id())
            .contains("A trigger has no error output")
            .contains("not safe to simulate");
      }
      for (var f : t.fields()) {
        assertThat(f.help()).as(t.id() + "." + f.name()).isNotBlank();
        assertThat(f.label()).as(t.id() + "." + f.name()).isNotBlank();
        if (f.help().contains("{{path}}") && !f.name().equals("device")) {
          assertThat(f.templates()).as(t.id() + "." + f.name() + " templates").isTrue();
        }
        if (f.templates()) {
          assertThat(f.help()).as(t.id() + "." + f.name() + " says {{path}}").contains("{{path}}");
        }
        if (f.showWhen() != null && !f.showWhen().isEmpty()) {
          var m = Pattern.compile("([A-Za-z]+)(!?=)(.+)").matcher(f.showWhen());
          assertThat(m.matches()).as(t.id() + "." + f.name() + " " + f.showWhen()).isTrue();
          var other = t.fields().stream().filter(x -> x.name().equals(m.group(1))).findFirst();
          assertThat(other).as(t.id() + "." + f.name() + " names a field").isPresent();
          if (!other.get().options().isEmpty()) {
            for (String v : m.group(3).split("\\|")) {
              assertThat(other.get().options()).as(t.id() + "." + f.name() + " " + v).contains(v);
            }
          }
        }
      }
    }
  }

  @Test
  void theServiceTypeHoldsEveryCredentialWithThePasswordSecret() {
    Engine engine = Engine.builder().classPathNodeTypes(false).nodeTypes(GowaService.class).build();
    engine.start();
    try {
      var gowa =
          engine.monitor().serviceTypes().stream()
              .filter(s -> s.id().equals("gowa"))
              .findFirst()
              .orElseThrow();
      assertThat(gowa.name()).isEqualTo("GOWA server");
      assertThat(gowa.fields())
          .extracting("name")
          .containsExactly("url", "username", "password", "deviceId", "skipTlsChecks");
      for (var f : gowa.fields()) {
        assertThat(f.help()).as(f.name()).isNotBlank();
        assertThat(f.kind())
            .as(f.name())
            .isEqualTo(
                switch (f.name()) {
                  case "password" -> "secret";
                  case "skipTlsChecks" -> "boolean";
                  default -> "text";
                });
      }
      assertThat(gowa.fields().getLast().defaultValue().asBoolean()).isFalse();
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  @Test
  void theServiceRecordDoesNotPrintThePassword() {
    assertThat(new GowaService("http://g", "u", "pw-123", "d", false).toString())
        .doesNotContain("pw-123");
  }

  @Test
  void theTriggerHasAListenerAndARequiredSecret() {
    NodeTypeInfo in =
        load().stream().filter(t -> t.id().equals("whatsapp-in")).findFirst().orElseThrow();
    assertThat(in.kind()).isEqualTo("trigger");
    var listener = in.fields().stream().filter(f -> f.name().equals("listener")).findFirst();
    assertThat(listener.get().kind()).isEqualTo("listener");
    var secret = in.fields().stream().filter(f -> f.name().equals("secret")).findFirst().get();
    assertThat(secret.kind()).isEqualTo("secret");
    assertThat(secret.required()).isTrue();
  }

  @Test
  void textsNeverSayABareMessageForAWhatsappMessage() {
    for (NodeTypeInfo t : load()) {
      check(t.id(), t.description());
      for (var f : t.fields()) {
        check(t.id() + "." + f.name(), f.label() + " / " + f.help());
      }
    }
  }

  /** Allowed: "WhatsApp message", "Modcron message", GOWA's own field and event names. */
  private static void check(String where, String text) {
    String t =
        text.replace("message_id", "")
            .replace("reply_message_id", "")
            .replace("{ok: true, message}", "")
            .replace("<message>", "")
            .replace("'message'", "");
    var m = BARE_WHATSAPP_MESSAGE.matcher(t);
    if (m.find()) {
      int at = m.start();
      throw new AssertionError(
          where
              + ": bare 'message' in ..."
              + t.substring(Math.max(0, at - 40), Math.min(t.length(), at + 30))
              + "...");
    }
  }

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(TYPES.toArray(Class<?>[]::new))
            .nodeTypes(GowaService.class)
            .build();
    engine.start();
    try {
      return engine.monitor().nodeTypes();
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }
}
