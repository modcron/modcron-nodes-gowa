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
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "whatsapp-message",
    name = "WhatsApp Message",
    category = "whatsapp",
    icon = "message-2",
    simulateSafe = false,
    description =
        "Acts on one WhatsApp message in a chat through a GOWA server: react (with an emoji),"
            + " revoke (delete for everyone), delete (for this device only), edit (your own"
            + " WhatsApp message, within WhatsApp's time limit), read (mark as read), star, unstar,"
            + " forward (to another chat) or download (the media of an image, video, audio, sticker"
            + " or document WhatsApp message). The WhatsApp message and chat default to the one a"
            + " WhatsApp In node put in the payload. Download adds the media to the Modcron message"
            + " as an attachment (up to 50 MB) and writes GOWA's results plus the attachment's name"
            + " (attachment) to the result path; every other operation writes GOWA's results."
            + Help.ERRORS
            + " So does a download whose file GOWA does not offer for fetching. The change really"
            + " happens in WhatsApp even in a preview, so this node is not safe to simulate.")
public class WhatsappMessage implements ProcessNode<WhatsappMessage.Config> {

  static final List<String> OPERATIONS =
      List.of("react", "revoke", "delete", "edit", "read", "star", "unstar", "forward", "download");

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
                "react",
                "revoke",
                "delete",
                "edit",
                "read",
                "star",
                "unstar",
                "forward",
                "download"
              },
              defaultValue = "\"read\"",
              help =
                  "What to do with the WhatsApp message. revoke deletes it for everyone; delete"
                      + " deletes it on this device only.")
          String operation,
      @Field(
              label = "WhatsApp message id",
              kind = FieldKind.TEXT,
              required = true,
              defaultValue = "\"{{payload.payload.id}}\"",
              help = Help.WHATSAPP_MESSAGE_ID,
              templates = true)
          String messageId,
      @Field(
              label = "Chat",
              kind = FieldKind.TEXT,
              defaultValue = "\"{{payload.payload.chat_id}}\"",
              showWhen = "operation!=forward",
              help = "The chat the WhatsApp message is in. " + Help.CHAT,
              templates = true)
          String chat,
      @Field(
              label = "Emoji",
              kind = FieldKind.TEXT,
              defaultValue = "\"👍\"",
              showWhen = "operation=react",
              help =
                  "react: the emoji to react with. Empty removes your reaction. May use"
                      + " {{path}}.",
              templates = true)
          String emoji,
      @Field(
              label = "New text",
              kind = FieldKind.MULTILINE,
              showWhen = "operation=edit",
              help = "edit: the new text of the WhatsApp message. May use {{path}}.",
              templates = true)
          String text,
      @Field(
              label = "Forward to",
              kind = FieldKind.TEXT,
              showWhen = "operation=forward",
              help =
                  "forward: the chat to forward the WhatsApp message to. GOWA finds the WhatsApp"
                      + " message by its id in its own chat storage, so no source chat is needed. "
                      + Help.CHAT,
              templates = true)
          String forwardTo,
      @Field(
              label = "Attachment name",
              kind = FieldKind.TEXT,
              showWhen = "operation=download",
              help =
                  "download: the name the attachment gets on the Modcron message. Empty uses the"
                      + " file name GOWA gives. May use {{path}}.",
              templates = true)
          String attachmentName,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help = Help.RESULT_PATH)
          String resultPath) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? "read" : c.operation();
    if (!OPERATIONS.contains(op)) {
      throw new NodeError("Unknown operation: " + op);
    }
    String id = Support.required(c.messageId(), in, "WhatsApp message id");
    String base = "/message/" + Support.enc(id) + "/";
    GowaClient gowa = GowaClients.of(host, c.service(), c.device(), in);
    try {
      if (op.equals("forward")) {
        String to = Support.required(c.forwardTo(), in, "chat to forward to");
        JsonNode r = gowa.results("POST", base + "forward", null, Support.object("phone", to));
        return Outputs.to("out", Support.write(in, c.resultPath(), r));
      }
      String chat = Support.required(c.chat(), in, "chat");
      if (op.equals("download")) {
        // The file is read into working memory reserved for it first, and attached from there.
        try (Downloads into =
            new Downloads(host.memory(), host.simulating())) {
          return Outputs.to("out", download(gowa, base, chat, c, in, into));
        }
      }
      ObjectNode body = Support.object("phone", chat);
      String path =
          switch (op) {
            case "react" -> {
              body.put("emoji", Support.text(c.emoji(), in));
              yield "reaction";
            }
            case "edit" -> {
              String text = Support.render(c.text(), in);
              if (text.isBlank()) {
                throw new NodeError("There is no new text");
              }
              body.put("message", text);
              yield "update";
            }
            default -> op; // revoke, delete, read, star, unstar
          };
      JsonNode r = gowa.results("POST", base + path, null, body);
      return Outputs.to("out", Support.write(in, c.resultPath(), r));
    } catch (GowaException e) {
      throw Support.fail(e);
    }
  }

  /**
   * GOWA saves the media on its server and answers with where: {@code file_url} (an address under
   * its statics) and {@code file_path}. The file is then fetched from the GOWA server itself, with
   * the service's credentials: the path of {@code file_url} on the server's origin, or else {@code
   * /<file_path>} under the base URL. The host in {@code file_url} is not used, as GOWA may not
   * know its own outside address.
   */
  private static Message download(
      GowaClient gowa, String base, String chat, Config c, Message in, Downloads into)
      throws GowaException, NodeError {
    JsonNode r =
        GowaClient.results(
            gowa.raw("GET", base + "download", Support.query("phone", chat), null, null));
    String fileUrl = r.path("file_url").asString("");
    String filePath = r.path("file_path").asString("");
    GowaClient.Raw file;
    if (!fileUrl.isBlank()) {
      String path;
      try {
        path = URI.create(fileUrl.strip()).getRawPath();
      } catch (IllegalArgumentException e) {
        throw new NodeError("GOWA's file_url for the media is not a valid address");
      }
      if (path == null || path.isEmpty()) {
        throw new NodeError("GOWA's file_url for the media has no path");
      }
      file = gowa.downloadOnOrigin(path, into);
    } else if (!filePath.isBlank()) {
      String p = filePath.strip().replace('\\', '/');
      while (p.startsWith("./")) {
        p = p.substring(2);
      }
      if (p.startsWith("/") || p.contains("..")) {
        throw new NodeError("GOWA saved the media outside its statics, so it cannot be fetched");
      }
      StringBuilder enc = new StringBuilder();
      for (String seg : p.split("/")) {
        enc.append('/').append(Support.enc(seg));
      }
      file = gowa.download(enc.toString(), into);
    } else {
      throw new NodeError("GOWA gave no file_url or file_path for the media");
    }
    String name = Support.text(c.attachmentName(), in);
    if (name.isEmpty()) {
      name = r.path("filename").asString("");
    }
    if (name.isBlank()) {
      name = id(r);
    }
    String type = file.contentType();
    ObjectNode result = r.isObject() ? ((ObjectNode) r).deepCopy() : Support.F.objectNode();
    result.put("attachment", name);
    return Support.write(into.attach(in, name, type, file.body()), c.resultPath(), result);
  }

  private static String id(JsonNode r) {
    String id = r.path("message_id").asString("");
    return id.isBlank() ? "whatsapp-media" : id;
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
    Support.need("messageId", c.messageId(), "a WhatsApp message id", problems);
    if (op.equals("forward")) {
      Support.need("forwardTo", c.forwardTo(), "a chat to forward to", problems);
    } else {
      Support.need("chat", c.chat(), "a chat", problems);
    }
    if (op.equals("edit")) {
      Support.need("text", c.text(), "a new text", problems);
    }
    for (String[] f :
        new String[][] {
          {"device", c.device()}, {"messageId", c.messageId()}, {"chat", c.chat()},
          {"emoji", c.emoji()}, {"text", c.text()}, {"forwardTo", c.forwardTo()},
          {"attachmentName", c.attachmentName()}
        }) {
      Support.checkTemplate(f[0], f[1], problems);
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }
}
