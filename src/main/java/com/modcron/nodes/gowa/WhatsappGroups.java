// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.Attachment;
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
import java.util.Set;
import tools.jackson.databind.JsonNode;

@NodeType(
    id = "whatsapp-groups",
    name = "WhatsApp Groups",
    category = "whatsapp",
    icon = "users-group",
    simulateSafe = false,
    description =
        "Reads and manages WhatsApp groups through a GOWA server: info, create, participants"
            + " (list), add, remove, promote and demote participants, requests (list the requests"
            + " to join), approve-requests and reject-requests, join (with an invite link),"
            + " info-from-link (without joining), invite-link and reset-invite-link, set-name,"
            + " set-photo (from an attachment of the Modcron message; none removes the photo),"
            + " set-locked (only admins change the group's info), set-announce (only admins send"
            + " WhatsApp messages), set-topic (the description) and leave. Most changes need the"
            + " device's account to be an admin of the group. The result is written to the result"
            + " path: GOWA's results."
            + Help.ERRORS
            + " So does an attachment name the Modcron message does not have. The changes really"
            + " happen in WhatsApp even in a preview, so this node is not safe to simulate.")
public class WhatsappGroups implements ProcessNode<WhatsappGroups.Config> {

  static final List<String> OPERATIONS =
      List.of(
          "info",
          "create",
          "participants",
          "add",
          "remove",
          "promote",
          "demote",
          "requests",
          "approve-requests",
          "reject-requests",
          "join",
          "info-from-link",
          "invite-link",
          "reset-invite-link",
          "set-name",
          "set-photo",
          "set-locked",
          "set-announce",
          "set-topic",
          "leave");

  static final Set<String> NO_GROUP = Set.of("create", "join", "info-from-link");

  static final Set<String> WITH_PARTICIPANTS =
      Set.of("create", "add", "remove", "promote", "demote", "approve-requests", "reject-requests");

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
                "info",
                "create",
                "participants",
                "add",
                "remove",
                "promote",
                "demote",
                "requests",
                "approve-requests",
                "reject-requests",
                "join",
                "info-from-link",
                "invite-link",
                "reset-invite-link",
                "set-name",
                "set-photo",
                "set-locked",
                "set-announce",
                "set-topic",
                "leave"
              },
              defaultValue = "\"info\"",
              help = "What to do. The fields below show only for the operations that use them.")
          String operation,
      @Field(
              label = "Group",
              kind = FieldKind.TEXT,
              defaultValue = "\"{{payload.payload.chat_id}}\"",
              showWhen = "operation!=create|join|info-from-link",
              help = Help.GROUP,
              templates = true)
          String group,
      @Field(
              label = "Title",
              kind = FieldKind.TEXT,
              showWhen = "operation=create",
              help = "create: the new group's name. May use {{path}}.",
              templates = true)
          String title,
      @Field(
              label = "Participants",
              kind = FieldKind.LIST,
              showWhen =
                  "operation=create|add|remove|promote|demote|approve-requests|reject-requests",
              help =
                  Help.PARTICIPANTS
                      + " create: the first members; approve-requests and reject-requests: the"
                      + " people whose requests to join are answered.",
              templates = true)
          List<String> participants,
      @Field(
              label = "Invite link",
              kind = FieldKind.TEXT,
              showWhen = "operation=join|info-from-link",
              help =
                  "join and info-from-link: the group's invite link, such as"
                      + " https://chat.whatsapp.com/AbCdEf123. May use {{path}}.",
              templates = true)
          String link,
      @Field(
              label = "Name",
              kind = FieldKind.TEXT,
              showWhen = "operation=set-name",
              help =
                  "set-name: the group's new name (WhatsApp allows 25 characters). May use"
                      + " {{path}}.",
              templates = true)
          String name,
      @Field(
              label = "Photo attachment",
              kind = FieldKind.TEXT,
              showWhen = "operation=set-photo",
              help =
                  "set-photo: the name of the Modcron message's attachment to use as the group's"
                      + " photo (JPEG is best). Empty removes the photo. May use {{path}}.",
              templates = true)
          String photo,
      @Field(
              label = "Locked",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              showWhen = "operation=set-locked",
              help =
                  "set-locked: on lets only admins change the group's name, photo and topic; off"
                      + " lets every participant.")
          Boolean locked,
      @Field(
              label = "Announce",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              showWhen = "operation=set-announce",
              help =
                  "set-announce: on lets only admins send WhatsApp messages to the group; off lets"
                      + " every participant.")
          Boolean announce,
      @Field(
              label = "Topic",
              kind = FieldKind.MULTILINE,
              showWhen = "operation=set-topic",
              help = "set-topic: the group's description. Empty removes it. May use {{path}}.",
              templates = true)
          String topic,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help = Help.RESULT_PATH)
          String resultPath) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? "info" : c.operation();
    if (!OPERATIONS.contains(op)) {
      throw new NodeError("Unknown operation: " + op);
    }
    String group = NO_GROUP.contains(op) ? null : Support.required(c.group(), in, "group");
    List<String> people = List.of();
    if (WITH_PARTICIPANTS.contains(op)) {
      people = Support.texts(c.participants(), in);
      if (people.isEmpty()) {
        throw new NodeError("There are no participants");
      }
    }
    GowaClient gowa = GowaClients.of(host, c.service(), c.device(), in);
    try {
      JsonNode r =
          switch (op) {
            case "info" -> get(gowa, "/group/info", "group_id", group);
            case "create" ->
                post(
                    gowa,
                    "/group",
                    "title",
                    Support.required(c.title(), in, "title"),
                    "participants",
                    Support.array(people));
            case "participants" -> get(gowa, "/group/participants", "group_id", group);
            case "add" -> members(gowa, "/group/participants", group, people);
            case "remove", "promote", "demote" ->
                members(gowa, "/group/participants/" + op, group, people);
            case "requests" -> get(gowa, "/group/participant-requests", "group_id", group);
            case "approve-requests" ->
                members(gowa, "/group/participant-requests/approve", group, people);
            case "reject-requests" ->
                members(gowa, "/group/participant-requests/reject", group, people);
            case "join" ->
                post(
                    gowa,
                    "/group/join-with-link",
                    "link",
                    Support.required(c.link(), in, "invite link"));
            case "info-from-link" ->
                get(
                    gowa,
                    "/group/info-from-link",
                    "link",
                    Support.required(c.link(), in, "invite link"));
            case "invite-link", "reset-invite-link" ->
                gowa.results(
                    "GET",
                    "/group/invite-link",
                    Support.query(
                        "group_id",
                        group,
                        "reset",
                        op.equals("reset-invite-link") ? "true" : "false"),
                    null);
            case "set-name" ->
                post(
                    gowa,
                    "/group/name",
                    "group_id",
                    group,
                    "name",
                    Support.required(c.name(), in, "name"));
            case "set-photo" -> {
              Multipart form = new Multipart().field("group_id", group);
              String name = Support.text(c.photo(), in);
              if (!name.isEmpty()) {
                Attachment a = Support.attachment(in, name);
                form.file("photo", a.name(), a.contentType(), a.copyBytes());
              }
              yield gowa.results("POST", "/group/photo", form);
            }
            case "set-locked" ->
                post(
                    gowa,
                    "/group/locked",
                    "group_id",
                    group,
                    "locked",
                    !Boolean.FALSE.equals(c.locked()));
            case "set-announce" ->
                post(
                    gowa,
                    "/group/announce",
                    "group_id",
                    group,
                    "announce",
                    !Boolean.FALSE.equals(c.announce()));
            case "set-topic" ->
                post(
                    gowa,
                    "/group/topic",
                    "group_id",
                    group,
                    "topic",
                    Support.render(c.topic(), in).strip());
            default -> post(gowa, "/group/leave", "group_id", group);
          };
      return Outputs.to("out", Support.write(in, c.resultPath(), r));
    } catch (GowaException e) {
      throw Support.fail(e);
    }
  }

  private static JsonNode get(GowaClient gowa, String path, String name, String value)
      throws GowaException, NodeError {
    return gowa.results("GET", path, Support.query(name, value), null);
  }

  private static JsonNode post(GowaClient gowa, String path, Object... fields)
      throws GowaException, NodeError {
    return gowa.results("POST", path, null, Support.object(fields));
  }

  private static JsonNode members(GowaClient gowa, String path, String group, List<String> people)
      throws GowaException, NodeError {
    return post(gowa, path, "group_id", group, "participants", Support.array(people));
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
    if (!NO_GROUP.contains(op)) {
      Support.need("group", c.group(), "a group", problems);
    }
    if (WITH_PARTICIPANTS.contains(op)
        && (c.participants() == null || c.participants().stream().allMatch(Support::blank))) {
      problems.add(Problem.error("participants", "This operation needs participants."));
    }
    switch (op) {
      case "create" -> Support.need("title", c.title(), "a title", problems);
      case "join", "info-from-link" -> Support.need("link", c.link(), "an invite link", problems);
      case "set-name" -> Support.need("name", c.name(), "a name", problems);
      default -> {}
    }
    for (String[] f :
        new String[][] {
          {"device", c.device()},
          {"group", c.group()},
          {"title", c.title()},
          {"link", c.link()},
          {"name", c.name()},
          {"photo", c.photo()},
          {"topic", c.topic()}
        }) {
      Support.checkTemplate(f[0], f[1], problems);
    }
    Support.checkTemplates("participants", c.participants(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }
}
