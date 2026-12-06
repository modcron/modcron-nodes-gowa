// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.nodes.gowa.FakeGowa.Reply;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The request shape of every operation of WhatsApp Chats, Groups and Users. */
class WhatsappChatsGroupsUsersTest extends GowaTestBase {
  static final String GROUP_EVENT =
      EVENT.replace("628222@s.whatsapp.net\",\"from", "120363@g.us\",\"from");

  @BeforeEach
  void answers() {
    gowa.any("{\"data\":[],\"pagination\":{\"total\":0}}");
  }

  static <C extends Record> C cfg(Class<C> type, String operation, Object... pairs) {
    Map<String, Object> m = new HashMap<>();
    m.put("operation", operation);
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((String) pairs[i], pairs[i + 1]);
    }
    return config(type, m);
  }

  String call() {
    var s = gowa.last();
    return s.method() + " " + s.path();
  }

  // ---- Chats

  @Test
  void listChatsWithFilters() throws Exception {
    JsonNode r =
        result(
            new WhatsappChats(),
            cfg(
                WhatsappChats.Config.class,
                "list-chats",
                "search",
                "{{payload.payload.body}}",
                "mediaOnly",
                true,
                "archived",
                "not-archived",
                "limit",
                10,
                "offset",
                20),
            EVENT);
    assertThat(call()).isEqualTo("GET /chats");
    assertThat(gowa.last().params())
        .containsExactly(
            Map.entry("limit", "10"),
            Map.entry("offset", "20"),
            Map.entry("search", "hi"),
            Map.entry("has_media", "true"),
            Map.entry("archived", "false"));
    assertThat(r.path("pagination").path("total").asInt()).isZero();

    result(new WhatsappChats(), cfg(WhatsappChats.Config.class, "list-chats"), EVENT);
    assertThat(gowa.last().params())
        .containsExactly(Map.entry("limit", "25"), Map.entry("offset", "0"));
  }

  @Test
  void chatMessagesWithFilters() throws Exception {
    result(
        new WhatsappChats(),
        cfg(
            WhatsappChats.Config.class,
            "chat-messages",
            "sentBy",
            "others",
            "startTime",
            "2026-12-01T00:00:00Z",
            "endTime",
            "",
            "mediaOnly",
            false),
        EVENT);
    assertThat(call()).isEqualTo("GET /chat/628222%40s.whatsapp.net/messages");
    assertThat(gowa.last().params())
        .containsExactly(
            Map.entry("limit", "25"),
            Map.entry("offset", "0"),
            Map.entry("start_time", "2026-12-01T00:00:00Z"),
            Map.entry("is_from_me", "false"));
  }

  @Test
  void pinArchiveAndDisappearing() throws Exception {
    var node = new WhatsappChats();
    Object[][] cases = {
      {"pin", "/pin", "{\"pinned\":true}"},
      {"unpin", "/pin", "{\"pinned\":false}"},
      {"archive", "/archive", "{\"archived\":true}"},
      {"unarchive", "/archive", "{\"archived\":false}"},
    };
    for (Object[] c : cases) {
      result(node, cfg(WhatsappChats.Config.class, (String) c[0]), EVENT);
      assertThat(call()).isEqualTo("POST /chat/628222%40s.whatsapp.net" + c[1]);
      assertThat(gowa.last().body().toString()).isEqualTo(c[2]);
    }
    result(node, cfg(WhatsappChats.Config.class, "disappearing", "timer", "7d"), EVENT);
    assertThat(call()).isEqualTo("POST /chat/628222%40s.whatsapp.net/disappearing");
    assertThat(gowa.last().body().toString()).isEqualTo("{\"timer_seconds\":604800}");
    result(node, cfg(WhatsappChats.Config.class, "disappearing"), EVENT);
    assertThat(gowa.last().body().toString()).isEqualTo("{\"timer_seconds\":0}");
  }

  @Test
  void chatsValidate() {
    var d = TestHost.draft(false, false, Set.of());
    var node = new WhatsappChats();
    assertThat(node.validate(cfg(WhatsappChats.Config.class, "list-chats", "chat", ""), d))
        .isEmpty();
    assertThat(
            WhatsappSendTest.fields(
                node.validate(cfg(WhatsappChats.Config.class, "pin", "chat", ""), d)))
        .containsExactly("chat");
    assertThat(
            WhatsappSendTest.fields(
                node.validate(cfg(WhatsappChats.Config.class, "list-chats", "limit", 0), d)))
        .containsExactly("limit");
  }

  // ---- Groups

  @Test
  void groupReadsAreGetsWithTheGroupId() throws Exception {
    var node = new WhatsappGroups();
    Map<String, String> paths =
        Map.of(
            "info", "/group/info",
            "participants", "/group/participants",
            "requests", "/group/participant-requests");
    for (var e : paths.entrySet()) {
      result(node, cfg(WhatsappGroups.Config.class, e.getKey()), GROUP_EVENT);
      assertThat(call()).isEqualTo("GET " + e.getValue());
      assertThat(gowa.last().params()).containsExactly(Map.entry("group_id", "120363@g.us"));
    }
    result(node, cfg(WhatsappGroups.Config.class, "invite-link"), GROUP_EVENT);
    assertThat(call()).isEqualTo("GET /group/invite-link");
    assertThat(gowa.last().params())
        .containsExactly(Map.entry("group_id", "120363@g.us"), Map.entry("reset", "false"));
    result(node, cfg(WhatsappGroups.Config.class, "reset-invite-link"), GROUP_EVENT);
    assertThat(gowa.last().params()).containsEntry("reset", "true");
  }

  @Test
  void participantChangesPostTheGroupAndTheList() throws Exception {
    var node = new WhatsappGroups();
    Map<String, String> paths =
        Map.of(
            "add", "/group/participants",
            "remove", "/group/participants/remove",
            "promote", "/group/participants/promote",
            "demote", "/group/participants/demote",
            "approve-requests", "/group/participant-requests/approve",
            "reject-requests", "/group/participant-requests/reject");
    for (var e : paths.entrySet()) {
      result(
          node,
          cfg(
              WhatsappGroups.Config.class,
              e.getKey(),
              "participants",
              List.of("628333", "{{payload.payload.from}}", " ")),
          GROUP_EVENT);
      assertThat(call()).as(e.getKey()).isEqualTo("POST " + e.getValue());
      assertThat(gowa.last().body().toString())
          .isEqualTo(
              "{\"group_id\":\"120363@g.us\",\"participants\":[\"628333\",\"628222@s.whatsapp.net\"]}");
    }
  }

  @Test
  void createJoinAndInfoFromLink() throws Exception {
    var node = new WhatsappGroups();
    result(
        node,
        cfg(
            WhatsappGroups.Config.class,
            "create",
            "title",
            "Ops",
            "participants",
            List.of("628333")),
        EVENT);
    assertThat(call()).isEqualTo("POST /group");
    assertThat(gowa.last().body().toString())
        .isEqualTo("{\"title\":\"Ops\",\"participants\":[\"628333\"]}");

    result(
        node,
        cfg(WhatsappGroups.Config.class, "join", "link", "https://chat.whatsapp.com/Ab"),
        EVENT);
    assertThat(call()).isEqualTo("POST /group/join-with-link");
    assertThat(gowa.last().body().toString())
        .isEqualTo("{\"link\":\"https://chat.whatsapp.com/Ab\"}");

    result(
        node,
        cfg(WhatsappGroups.Config.class, "info-from-link", "link", "https://chat.whatsapp.com/Ab"),
        EVENT);
    assertThat(call()).isEqualTo("GET /group/info-from-link");
    assertThat(gowa.last().params())
        .containsExactly(Map.entry("link", "https://chat.whatsapp.com/Ab"));
  }

  @Test
  void groupSettings() throws Exception {
    var node = new WhatsappGroups();
    Object[][] cases = {
      {
        cfg(WhatsappGroups.Config.class, "set-name", "name", "New"),
        "/group/name",
        "{\"group_id\":\"120363@g.us\",\"name\":\"New\"}"
      },
      {
        cfg(WhatsappGroups.Config.class, "set-locked", "locked", false),
        "/group/locked",
        "{\"group_id\":\"120363@g.us\",\"locked\":false}"
      },
      {
        cfg(WhatsappGroups.Config.class, "set-locked"),
        "/group/locked",
        "{\"group_id\":\"120363@g.us\",\"locked\":true}"
      },
      {
        cfg(WhatsappGroups.Config.class, "set-announce", "announce", true),
        "/group/announce",
        "{\"group_id\":\"120363@g.us\",\"announce\":true}"
      },
      {
        cfg(WhatsappGroups.Config.class, "set-topic", "topic", " About us "),
        "/group/topic",
        "{\"group_id\":\"120363@g.us\",\"topic\":\"About us\"}"
      },
      {
        cfg(WhatsappGroups.Config.class, "set-topic"),
        "/group/topic",
        "{\"group_id\":\"120363@g.us\",\"topic\":\"\"}"
      },
      {cfg(WhatsappGroups.Config.class, "leave"), "/group/leave", "{\"group_id\":\"120363@g.us\"}"},
    };
    for (Object[] c : cases) {
      result(node, (WhatsappGroups.Config) c[0], GROUP_EVENT);
      assertThat(call()).isEqualTo("POST " + c[1]);
      assertThat(gowa.last().body().toString()).isEqualTo(c[2]);
    }
  }

  @Test
  void setPhotoUploadsTheAttachmentOrRemovesThePhoto() throws Exception {
    var node = new WhatsappGroups();
    byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 1, 2, 3};
    Message in = TestMessage.of(GROUP_EVENT).withAttachment("logo.jpg", "image/jpeg", jpeg);
    run(node, cfg(WhatsappGroups.Config.class, "set-photo", "photo", "logo.jpg"), in);
    var s = gowa.last();
    assertThat(s.method() + " " + s.path()).isEqualTo("POST /group/photo");
    assertThat(s.fields()).containsExactly(Map.entry("group_id", "120363@g.us"));
    assertThat(s.file("photo").data()).isEqualTo(jpeg);
    assertThat(s.file("photo").contentType()).isEqualTo("image/jpeg");

    run(node, cfg(WhatsappGroups.Config.class, "set-photo"), in);
    assertThat(gowa.last().parts()).hasSize(1);
    assertThat(gowa.last().fields()).containsExactly(Map.entry("group_id", "120363@g.us"));
  }

  @Test
  void groupErrorsAndValidation() {
    var node = new WhatsappGroups();
    assertThat(error(node, cfg(WhatsappGroups.Config.class, "add"), TestMessage.of(GROUP_EVENT)))
        .isEqualTo("There are no participants");
    assertThat(
            error(node, cfg(WhatsappGroups.Config.class, "set-name"), TestMessage.of(GROUP_EVENT)))
        .isEqualTo("There is no name");
    assertThat(gowa.seen).isEmpty();
    var d = TestHost.draft(false, false, Set.of());
    assertThat(
            WhatsappSendTest.fields(node.validate(cfg(WhatsappGroups.Config.class, "create"), d)))
        .containsExactly("participants", "title");
    assertThat(WhatsappSendTest.fields(node.validate(cfg(WhatsappGroups.Config.class, "join"), d)))
        .containsExactly("link");
    assertThat(node.validate(cfg(WhatsappGroups.Config.class, "leave"), d)).isEmpty();
  }

  // ---- Users

  @Test
  void userLookups() throws Exception {
    var node = new WhatsappUsers();
    for (String op : List.of("info", "check", "business-profile")) {
      result(node, cfg(WhatsappUsers.Config.class, op), EVENT);
      assertThat(call()).isEqualTo("GET /user/" + op);
      assertThat(gowa.last().params()).containsExactly(Map.entry("phone", "628222@s.whatsapp.net"));
    }
    result(
        node, cfg(WhatsappUsers.Config.class, "avatar", "user", "628999", "preview", true), EVENT);
    assertThat(call()).isEqualTo("GET /user/avatar");
    assertThat(gowa.last().params())
        .containsExactly(
            Map.entry("phone", "628999"),
            Map.entry("is_preview", "true"),
            Map.entry("is_community", "false"));
    for (String op : List.of("my-contacts", "my-groups", "my-privacy")) {
      result(node, cfg(WhatsappUsers.Config.class, op), EVENT);
      assertThat(call()).isEqualTo("GET /user/my/" + op.substring(3));
      assertThat(gowa.last().query()).isNull();
    }
  }

  @Test
  void aHiddenAvatarIsAnError() throws Exception {
    freshFake();
    gowa.on(
        "GET",
        "/user/avatar",
        Reply.error(403, "AVATAR_HIDDEN", "the user has hidden their profile picture from you"));
    assertThat(
            error(
                new WhatsappUsers(),
                cfg(WhatsappUsers.Config.class, "avatar"),
                TestMessage.of(EVENT)))
        .isEqualTo(
            "GOWA answered 403 AVATAR_HIDDEN: the user has hidden their profile picture from you");
  }

  @Test
  void usersValidate() {
    var d = TestHost.draft(false, false, Set.of());
    var node = new WhatsappUsers();
    assertThat(node.validate(cfg(WhatsappUsers.Config.class, "my-groups", "user", ""), d))
        .isEmpty();
    assertThat(
            WhatsappSendTest.fields(
                node.validate(cfg(WhatsappUsers.Config.class, "check", "user", ""), d)))
        .containsExactly("user");
  }
}
