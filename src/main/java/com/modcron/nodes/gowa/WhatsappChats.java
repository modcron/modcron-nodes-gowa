// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

@NodeType(
    id = "whatsapp-chats",
    name = "WhatsApp Chats",
    category = "whatsapp",
    icon = "messages",
    simulateSafe = false,
    description =
        "Reads and changes chats through a GOWA server: list-chats lists the device's chats,"
            + " chat-messages lists the WhatsApp messages GOWA has stored for one chat, pin and"
            + " unpin, archive and unarchive change a chat, and disappearing sets its timer for"
            + " disappearing WhatsApp messages. Lists come from GOWA's own chat storage, a page at"
            + " a time (limit and offset). The result is written to the result path: GOWA's"
            + " results, {data, pagination} for a list."
            + Help.ERRORS
            + " The changes really happen in WhatsApp even in a preview, so this node is not safe"
            + " to simulate.")
public class WhatsappChats implements ProcessNode<WhatsappChats.Config> {

  static final List<String> OPERATIONS =
      List.of(
          "list-chats", "chat-messages", "pin", "unpin", "archive", "unarchive", "disappearing");

  static final Map<String, Integer> TIMERS =
      Map.of("off", 0, "24h", 86400, "7d", 604800, "90d", 7776000);

  public record Config(
      @Field(
              label = "Service",
              kind = FieldKind.SERVICE,
              serviceType = "gowa",
              required = true,
              help = Help.SERVICE)
          String service,
      @Field(label = "Device id", kind = FieldKind.TEXT, help = Help.DEVICE, templates = true)
          String device,
      @Field(
              label = "Operation",
              kind = FieldKind.SELECT,
              required = true,
              options = {
                "list-chats",
                "chat-messages",
                "pin",
                "unpin",
                "archive",
                "unarchive",
                "disappearing"
              },
              defaultValue = "\"list-chats\"",
              help = "What to do. The fields below show only for the operations that use them.")
          String operation,
      @Field(
              label = "Chat",
              kind = FieldKind.TEXT,
              defaultValue = "\"{{payload.payload.chat_id}}\"",
              showWhen = "operation!=list-chats",
              help = Help.CHAT,
              templates = true)
          String chat,
      @Field(
              label = "Search",
              kind = FieldKind.TEXT,
              showWhen = "operation=list-chats|chat-messages",
              help =
                  "Optional. list-chats: chats whose name contains this; chat-messages: WhatsApp"
                      + " messages whose text contains this. May use {{path}}.",
              templates = true)
          String search,
      @Field(
              label = "Limit",
              kind = FieldKind.NUMBER,
              defaultValue = "25",
              showWhen = "operation=list-chats|chat-messages",
              help = "How many to list at most. Empty uses GOWA's default.")
          Integer limit,
      @Field(
              label = "Offset",
              kind = FieldKind.NUMBER,
              defaultValue = "0",
              showWhen = "operation=list-chats|chat-messages",
              help = "How many to skip first, for the next page.")
          Integer offset,
      @Field(
              label = "With media only",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=list-chats|chat-messages",
              help =
                  "list-chats: only chats with media; chat-messages: only WhatsApp messages with"
                      + " media.")
          Boolean mediaOnly,
      @Field(
              label = "Archived",
              kind = FieldKind.SELECT,
              options = {"any", "archived", "not-archived"},
              defaultValue = "\"any\"",
              showWhen = "operation=list-chats",
              help = "list-chats: any chat, archived chats only, or chats that are not archived.")
          String archived,
      @Field(
              label = "Sent by",
              kind = FieldKind.SELECT,
              options = {"anyone", "me", "others"},
              defaultValue = "\"anyone\"",
              showWhen = "operation=chat-messages",
              help =
                  "chat-messages: all WhatsApp messages, only those this device's account sent, or"
                      + " only those it received.")
          String sentBy,
      @Field(
              label = "From",
              kind = FieldKind.TEXT,
              showWhen = "operation=chat-messages",
              help =
                  "chat-messages: optional. Only WhatsApp messages from this time on, ISO 8601"
                      + " (2026-12-01T00:00:00Z). May use {{path}}.",
              templates = true)
          String startTime,
      @Field(
              label = "Until",
              kind = FieldKind.TEXT,
              showWhen = "operation=chat-messages",
              help =
                  "chat-messages: optional. Only WhatsApp messages up to this time, ISO 8601. May"
                      + " use {{path}}.",
              templates = true)
          String endTime,
      @Field(
              label = "Timer",
              kind = FieldKind.SELECT,
              options = {"off", "24h", "7d", "90d"},
              defaultValue = "\"off\"",
              showWhen = "operation=disappearing",
              help =
                  "disappearing: how long new WhatsApp messages in the chat stay; off keeps them."
                      + " WhatsApp allows only these values.")
          String timer,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help = Help.RESULT_PATH)
          String resultPath) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? "list-chats" : c.operation();
    if (!OPERATIONS.contains(op)) {
      throw new NodeError("Unknown operation: " + op);
    }
    GowaClient gowa = GowaClients.of(host, c.service(), c.device(), in);
    try {
      JsonNode r;
      if (op.equals("list-chats")) {
        String archived =
            switch (c.archived() == null ? "any" : c.archived()) {
              case "archived" -> "true";
              case "not-archived" -> "false";
              default -> null;
            };
        r =
            gowa.results(
                "GET",
                "/chats",
                Support.query(
                    "limit", num(c.limit()),
                    "offset", num(c.offset()),
                    "search", Support.text(c.search(), in),
                    "has_media", Boolean.TRUE.equals(c.mediaOnly()) ? "true" : null,
                    "archived", archived),
                null);
      } else {
        String chat = "/chat/" + Support.enc(Support.required(c.chat(), in, "chat")) + "/";
        r =
            switch (op) {
              case "chat-messages" -> {
                String fromMe =
                    switch (c.sentBy() == null ? "anyone" : c.sentBy()) {
                      case "me" -> "true";
                      case "others" -> "false";
                      default -> null;
                    };
                yield gowa.results(
                    "GET",
                    chat + "messages",
                    Support.query(
                        "limit", num(c.limit()),
                        "offset", num(c.offset()),
                        "start_time", Support.text(c.startTime(), in),
                        "end_time", Support.text(c.endTime(), in),
                        "media_only", Boolean.TRUE.equals(c.mediaOnly()) ? "true" : null,
                        "is_from_me", fromMe,
                        "search", Support.text(c.search(), in)),
                    null);
              }
              case "pin", "unpin" ->
                  gowa.results(
                      "POST", chat + "pin", null, Support.object("pinned", op.equals("pin")));
              case "archive", "unarchive" ->
                  gowa.results(
                      "POST",
                      chat + "archive",
                      null,
                      Support.object("archived", op.equals("archive")));
              default -> {
                Integer seconds = TIMERS.get(c.timer() == null ? "off" : c.timer());
                if (seconds == null) {
                  throw new NodeError("Timer must be off, 24h, 7d or 90d");
                }
                yield gowa.results(
                    "POST", chat + "disappearing", null, Support.object("timer_seconds", seconds));
              }
            };
      }
      return Outputs.to("out", Support.write(in, c.resultPath(), r));
    } catch (GowaException e) {
      throw Support.fail(e);
    }
  }

  private static String num(Integer n) {
    return n == null || n < 0 ? null : n.toString();
  }

  @Override
  public boolean skipsTlsChecks(Config c, com.modcron.node.ServiceView services) {
    return GowaService.skipsTlsChecks(services, c.service());
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Support.checkService(c.service(), problems);
    String op = c.operation();
    if (Support.blank(op) || !OPERATIONS.contains(op)) {
      problems.add(Problem.error("operation", "Choose an operation."));
      return problems;
    }
    if (!op.equals("list-chats")) {
      Support.need("chat", c.chat(), "a chat", problems);
    }
    if (c.limit() != null && c.limit() < 1) {
      problems.add(Problem.error("limit", "At least 1, or empty."));
    }
    if (c.offset() != null && c.offset() < 0) {
      problems.add(Problem.error("offset", "Not negative."));
    }
    for (String[] f :
        new String[][] {
          {"device", c.device()},
          {"chat", c.chat()},
          {"search", c.search()},
          {"startTime", c.startTime()},
          {"endTime", c.endTime()}
        }) {
      Support.checkTemplate(f[0], f[1], problems);
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }
}
