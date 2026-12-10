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
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "whatsapp-send",
    name = "WhatsApp Send",
    category = "whatsapp",
    icon = "brand-whatsapp",
    simulateSafe = false,
    description =
        "Sends a WhatsApp message to a chat through a GOWA server, one operation at a time: text,"
            + " image, file, video, audio, sticker, contact, location, link or poll; or typing,"
            + " which starts or stops the typing indicator in the chat. Media comes from an"
            + " attachment of the Modcron message (sent to GOWA as a multipart upload) or from a"
            + " URL that GOWA fetches itself; give exactly one. Text fields may use {{path}}. The"
            + " result is written to the result path: GOWA's results, {message_id, status} for a"
            + " sent WhatsApp message."
            + Help.ERRORS
            + " So do an attachment name the Modcron message does not have, and both or neither"
            + " of attachment and URL for media. The WhatsApp message really is sent even in a"
            + " preview, so this node is not safe to simulate.")
public class WhatsappSend implements ProcessNode<WhatsappSend.Config> {

  static final List<String> OPERATIONS =
      List.of(
          "text",
          "image",
          "file",
          "video",
          "audio",
          "sticker",
          "contact",
          "location",
          "link",
          "poll",
          "typing");

  static final Set<String> MEDIA = Set.of("image", "file", "video", "audio", "sticker");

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
                "text",
                "image",
                "file",
                "video",
                "audio",
                "sticker",
                "contact",
                "location",
                "link",
                "poll",
                "typing"
              },
              defaultValue = "\"text\"",
              help =
                  "What to send. typing starts or stops the typing indicator (GOWA's chat"
                      + " presence). The fields below show only for the operations that use"
                      + " them.")
          String operation,
      @Field(
              label = "Chat",
              kind = FieldKind.TEXT,
              required = true,
              defaultValue = "\"{{payload.payload.chat_id}}\"",
              help = Help.CHAT,
              templates = true)
          String chat,
      @Field(
              label = "Text",
              kind = FieldKind.MULTILINE,
              defaultValue = "\"{{payload.text}}\"",
              showWhen = "operation=text",
              help = "text: the text of the WhatsApp message. May use {{path}}.",
              templates = true)
          String text,
      @Field(
              label = "Caption",
              kind = FieldKind.MULTILINE,
              showWhen = "operation=image|file|video|link",
              help =
                  "The caption under the image, file, video or link. Optional. May use {{path}}.",
              templates = true)
          String caption,
      @Field(
              label = "Attachment",
              kind = FieldKind.TEXT,
              showWhen = "operation=image|file|video|audio|sticker",
              help =
                  "The name of the Modcron message's attachment to send; it is uploaded to GOWA."
                      + " Give this or a URL, not both. May use {{path}}.",
              templates = true)
          String attachment,
      @Field(
              label = "URL",
              kind = FieldKind.TEXT,
              showWhen = "operation=image|file|video|audio|sticker",
              help =
                  "The address GOWA downloads the media from itself (image_url, file_url and so"
                      + " on). Give this or an attachment, not both. May use {{path}}.",
              templates = true)
          String url,
      @Field(
              label = "View once",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=image|video",
              help = "Send the image or video as view once: the chat can open it a single time.")
          Boolean viewOnce,
      @Field(
              label = "Voice note",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              showWhen = "operation=audio",
              help =
                  "Send the audio as a voice note (GOWA's ptt). GOWA then needs ffmpeg to convert"
                      + " it.")
          Boolean voiceNote,
      @Field(
              label = "Reply to",
              kind = FieldKind.TEXT,
              showWhen = "operation=text|image|file|video|audio|sticker",
              help =
                  "Optional. The id of a WhatsApp message in the chat to reply to (quote), for"
                      + " example {{payload.payload.id}}. May use {{path}}.",
              templates = true)
          String replyTo,
      @Field(
              label = "Mentions",
              kind = FieldKind.LIST,
              showWhen = "operation=text|image|file|video",
              help =
                  "Optional. Phone numbers with country code to mention, one per entry; they need"
                      + " no @ in the text. @everyone mentions every participant of a group. Each"
                      + " entry may use {{path}}.",
              templates = true)
          List<String> mentions,
      @Field(
              label = "Contact name",
              kind = FieldKind.TEXT,
              showWhen = "operation=contact",
              help = "contact: the name on the contact card. May use {{path}}.",
              templates = true)
          String contactName,
      @Field(
              label = "Contact phone",
              kind = FieldKind.TEXT,
              showWhen = "operation=contact",
              help =
                  "contact: the phone number on the contact card, with country code. May use"
                      + " {{path}}.",
              templates = true)
          String contactPhone,
      @Field(
              label = "Latitude",
              kind = FieldKind.TEXT,
              showWhen = "operation=location",
              help =
                  "location: the latitude in decimal degrees, such as -7.797068. May use {{path}}.",
              templates = true)
          String latitude,
      @Field(
              label = "Longitude",
              kind = FieldKind.TEXT,
              showWhen = "operation=location",
              help =
                  "location: the longitude in decimal degrees, such as 110.370529. May use"
                      + " {{path}}.",
              templates = true)
          String longitude,
      @Field(
              label = "Link",
              kind = FieldKind.TEXT,
              showWhen = "operation=link",
              help = "link: the address to send with a preview. May use {{path}}.",
              templates = true)
          String link,
      @Field(
              label = "Question",
              kind = FieldKind.TEXT,
              showWhen = "operation=poll",
              help = "poll: the question. May use {{path}}.",
              templates = true)
          String question,
      @Field(
              label = "Options",
              kind = FieldKind.LIST,
              showWhen = "operation=poll",
              help =
                  "poll: the answers to choose from, one per entry. Each entry may use {{path}};"
                      + " an entry that is exactly one {{path}} holding a JSON array adds each of"
                      + " its values.",
              templates = true)
          List<String> options,
      @Field(
              label = "Answers allowed",
              kind = FieldKind.NUMBER,
              defaultValue = "1",
              showWhen = "operation=poll",
              help = "poll: how many answers one person may choose. At least 1.")
          Integer maxAnswers,
      @Field(
              label = "Typing",
              kind = FieldKind.SELECT,
              options = {"start", "stop"},
              defaultValue = "\"start\"",
              showWhen = "operation=typing",
              help = "typing: start or stop showing that you are typing in the chat.")
          String typing,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help = Help.RESULT_PATH)
          String resultPath) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? "text" : c.operation();
    if (!OPERATIONS.contains(op)) {
      throw new NodeError("Unknown operation: " + op);
    }
    String chat = Support.required(c.chat(), in, "chat");
    GowaClient gowa = GowaClients.of(host, c.service(), c.device(), in);
    try {
      JsonNode result =
          MEDIA.contains(op) ? sendMedia(gowa, op, chat, c, in) : sendJson(gowa, op, chat, c, in);
      return Outputs.to("out", Support.write(in, c.resultPath(), result));
    } catch (GowaException e) {
      throw Support.fail(e);
    }
  }

  private static JsonNode sendJson(GowaClient gowa, String op, String chat, Config c, Message in)
      throws GowaException, NodeError {
    ObjectNode body = Support.object("phone", chat);
    String path;
    switch (op) {
      case "text" -> {
        path = "/send/message";
        String text = Support.render(c.text(), in);
        if (text.isBlank()) {
          throw new NodeError("There is no text");
        }
        body.put("message", text);
        reply(body, c, in);
        mentions(body, c, in);
      }
      case "contact" -> {
        path = "/send/contact";
        body.put("contact_name", Support.required(c.contactName(), in, "contact name"));
        body.put("contact_phone", Support.required(c.contactPhone(), in, "contact phone"));
      }
      case "location" -> {
        path = "/send/location";
        body.put("latitude", number(Support.required(c.latitude(), in, "latitude"), "latitude"));
        body.put(
            "longitude", number(Support.required(c.longitude(), in, "longitude"), "longitude"));
      }
      case "link" -> {
        path = "/send/link";
        body.put("link", Support.required(c.link(), in, "link"));
        String caption = Support.render(c.caption(), in);
        if (!caption.isBlank()) {
          body.put("caption", caption);
        }
      }
      case "poll" -> {
        path = "/send/poll";
        body.put("question", Support.required(c.question(), in, "question"));
        List<String> options = Support.texts(c.options(), in);
        if (options.size() < 2) {
          throw new NodeError("A poll needs at least two options");
        }
        body.set("options", Support.array(options));
        int max = c.maxAnswers() == null ? 1 : c.maxAnswers();
        if (max < 1) {
          throw new NodeError("Answers allowed must be at least 1");
        }
        body.put("max_answer", Math.min(max, options.size()));
      }
      case "typing" -> {
        path = "/send/chat-presence";
        String action = Support.blank(c.typing()) ? "start" : c.typing();
        if (!action.equals("start") && !action.equals("stop")) {
          throw new NodeError("Typing must be start or stop");
        }
        body.put("action", action);
      }
      default -> throw new NodeError("Unknown operation: " + op);
    }
    return gowa.results("POST", path, null, body);
  }

  private static JsonNode sendMedia(GowaClient gowa, String op, String chat, Config c, Message in)
      throws GowaException, NodeError {
    String name = Support.text(c.attachment(), in);
    String url = Support.text(c.url(), in);
    if (name.isEmpty() == url.isEmpty()) {
      throw new NodeError(
          name.isEmpty()
              ? "Give an attachment or a URL for the " + op
              : "Give an attachment or a URL for the " + op + ", not both");
    }
    Multipart form = new Multipart().field("phone", chat);
    if (op.equals("image") || op.equals("file") || op.equals("video")) {
      String caption = Support.render(c.caption(), in);
      if (!caption.isBlank()) {
        form.field("caption", caption);
      }
      for (String m : Support.texts(c.mentions(), in)) {
        form.field("mentions", m);
      }
    }
    if ((op.equals("image") || op.equals("video")) && Boolean.TRUE.equals(c.viewOnce())) {
      form.field("view_once", "true");
    }
    if (op.equals("audio") && Boolean.TRUE.equals(c.voiceNote())) {
      form.field("ptt", "true");
    }
    String replyTo = Support.text(c.replyTo(), in);
    if (!replyTo.isEmpty()) {
      form.field("reply_message_id", replyTo);
    }
    if (url.isEmpty()) {
      Attachment a = Support.attachment(in, name);
      form.file(op, a.name(), a.contentType(), a.copyBytes());
    } else {
      form.field(op + "_url", url);
    }
    return gowa.results("POST", "/send/" + op, form);
  }

  private static void reply(ObjectNode body, Config c, Message in) throws NodeError {
    String replyTo = Support.text(c.replyTo(), in);
    if (!replyTo.isEmpty()) {
      body.put("reply_message_id", replyTo);
    }
  }

  private static void mentions(ObjectNode body, Config c, Message in) throws NodeError {
    List<String> m = Support.texts(c.mentions(), in);
    if (!m.isEmpty()) {
      body.set("mentions", Support.array(m));
    }
  }

  /** GOWA takes coordinates as text; check they are numbers first. */
  private static String number(String s, String what) throws NodeError {
    try {
      Double.parseDouble(s);
      return s;
    } catch (NumberFormatException e) {
      throw new NodeError("The " + what + " is not a number: " + s);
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
    Support.need("chat", c.chat(), "a chat", problems);
    for (String[] f :
        new String[][] {
          {"device", c.device()},
          {"chat", c.chat()},
          {"text", c.text()},
          {"caption", c.caption()},
          {"attachment", c.attachment()},
          {"url", c.url()},
          {"replyTo", c.replyTo()},
          {"contactName", c.contactName()},
          {"contactPhone", c.contactPhone()},
          {"latitude", c.latitude()},
          {"longitude", c.longitude()},
          {"link", c.link()},
          {"question", c.question()}
        }) {
      Support.checkTemplate(f[0], f[1], problems);
    }
    Support.checkTemplates("mentions", c.mentions(), problems);
    Support.checkTemplates("options", c.options(), problems);
    switch (op) {
      case "text" -> Support.need("text", c.text(), "a text", problems);
      case "contact" -> {
        Support.need("contactName", c.contactName(), "a contact name", problems);
        Support.need("contactPhone", c.contactPhone(), "a contact phone", problems);
      }
      case "location" -> {
        Support.need("latitude", c.latitude(), "a latitude", problems);
        Support.need("longitude", c.longitude(), "a longitude", problems);
      }
      case "link" -> Support.need("link", c.link(), "a link", problems);
      case "poll" -> {
        Support.need("question", c.question(), "a question", problems);
        if (c.options() == null || c.options().isEmpty()) {
          problems.add(Problem.error("options", "A poll needs options."));
        }
        if (c.maxAnswers() != null && c.maxAnswers() < 1) {
          problems.add(Problem.error("maxAnswers", "At least 1."));
        }
      }
      default -> {
        if (MEDIA.contains(op)) {
          boolean hasAttachment = !Support.blank(c.attachment());
          boolean hasUrl = !Support.blank(c.url());
          if (hasAttachment == hasUrl) {
            problems.add(
                Problem.error(
                    hasAttachment ? "url" : "attachment",
                    hasAttachment
                        ? "Give an attachment or a URL, not both."
                        : "Give an attachment or a URL."));
          }
        }
      }
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }
}
