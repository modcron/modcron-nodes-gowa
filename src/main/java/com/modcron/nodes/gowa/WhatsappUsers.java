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
import java.util.Set;
import tools.jackson.databind.JsonNode;

@NodeType(
    id = "whatsapp-users",
    name = "WhatsApp Users",
    category = "whatsapp",
    icon = "user-search",
    simulateSafe = false,
    description =
        "Looks up WhatsApp users and the device's own account through a GOWA server: info (a"
            + " user's verified name, status and devices), check (whether a phone number is on"
            + " WhatsApp), avatar (the address of a user's or group's profile picture),"
            + " my-contacts, my-groups (at most 500, a WhatsApp limit), my-privacy and"
            + " business-profile (of a WhatsApp business account). Nothing is changed, but each"
            + " lookup is a request to WhatsApp made by the device's account. The result is"
            + " written to the result path: GOWA's results, {data} for the my- lists."
            + Help.ERRORS
            + " An avatar the user hides or has not set is an error too (GOWA answers 403"
            + " AVATAR_HIDDEN or 404 AVATAR_NOT_SET). The lookups really reach WhatsApp even in a"
            + " preview, so this node is not safe to simulate.")
public class WhatsappUsers implements ProcessNode<WhatsappUsers.Config> {

  static final List<String> OPERATIONS =
      List.of(
          "info", "check", "avatar", "my-contacts", "my-groups", "my-privacy", "business-profile");

  static final Set<String> WITH_USER = Set.of("info", "check", "avatar", "business-profile");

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
                "check",
                "avatar",
                "my-contacts",
                "my-groups",
                "my-privacy",
                "business-profile"
              },
              defaultValue = "\"check\"",
              help = "What to look up. The my- operations are about the device's own account.")
          String operation,
      @Field(
              label = "User",
              kind = FieldKind.TEXT,
              defaultValue = "\"{{payload.payload.from}}\"",
              showWhen = "operation=info|check|avatar|business-profile",
              help =
                  "The user: a phone number with country code and no + (6289685028129) or a JID"
                      + " (6289685028129@s.whatsapp.net); for avatar also a group's JID. GOWA calls"
                      + " this field phone. The default is the sender of the WhatsApp message that"
                      + " a WhatsApp In node put in the payload. May use {{path}}.",
              templates = true)
          String user,
      @Field(
              label = "Preview",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=avatar",
              help = "avatar: the small preview picture instead of the full one.")
          Boolean preview,
      @Field(
              label = "Community",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=avatar",
              help = "avatar: the user is a WhatsApp community.")
          Boolean community,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help = Help.RESULT_PATH)
          String resultPath) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? "check" : c.operation();
    if (!OPERATIONS.contains(op)) {
      throw new NodeError("Unknown operation: " + op);
    }
    String user = WITH_USER.contains(op) ? Support.required(c.user(), in, "user") : null;
    GowaClient gowa = GowaClients.of(host, c.service(), c.device(), in);
    try {
      JsonNode r =
          switch (op) {
            case "info" -> gowa.results("GET", "/user/info", Support.query("phone", user), null);
            case "check" -> gowa.results("GET", "/user/check", Support.query("phone", user), null);
            case "avatar" ->
                gowa.results(
                    "GET",
                    "/user/avatar",
                    Support.query(
                        "phone",
                        user,
                        "is_preview",
                        Boolean.TRUE.equals(c.preview()) ? "true" : "false",
                        "is_community",
                        Boolean.TRUE.equals(c.community()) ? "true" : "false"),
                    null);
            case "business-profile" ->
                gowa.results("GET", "/user/business-profile", Support.query("phone", user), null);
            default -> gowa.results("GET", "/user/" + op.replace('-', '/'), null, null);
          };
      return Outputs.to("out", Support.write(in, c.resultPath(), r));
    } catch (GowaException e) {
      throw Support.fail(e);
    }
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
    if (WITH_USER.contains(op)) {
      Support.need("user", c.user(), "a user", problems);
    }
    Support.checkTemplate("device", c.device(), problems);
    Support.checkTemplate("user", c.user(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }
}
