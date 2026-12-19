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
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "gowa-request",
    name = "GOWA Request",
    category = "whatsapp",
    icon = "api",
    simulateSafe = false,
    description =
        "Any call to the GOWA REST API, for what the other WhatsApp nodes do not cover"
            + " (newsletters, scheduled sends, devices and login, calls, Chatwoot and anything"
            + " newer): a method, a path on the GOWA server such as /app/devices, a query, and a"
            + " JSON body or a multipart body whose files come from the Modcron message's"
            + " attachments. The service's Basic auth and the device (X-Device-Id) are sent as for"
            + " every node. Text fields may use {{path}}; in the path, values are encoded (write"
            + " {{{path}}} for a value that is itself a path). The result is written to the result"
            + " path: {status, body}, where body is GOWA's whole JSON answer (an empty object when"
            + " there is none). With Answer as attachment set, the answer is added to the Modcron"
            + " message as an attachment instead (for CSV exports and media files, up to 50 MB) and"
            + " the result is {status, contentType, size, attachment}. Anything GOWA answers with"
            + " an error status goes to the error output as 'GOWA answered <status> <code>:"
            + " <message>', and so do a path that is not on the GOWA server (it must start with a"
            + " single / and hold no scheme, no .. segment and no #), a body that is not valid"
            + " JSON, an attachment the Modcron message does not have, an answer that is not JSON"
            + " (unless it is kept as an attachment) or is larger than 10 MB, and a GOWA server"
            + " that cannot be reached. A throttled call (429) is tried again, five tries in all;"
            + " so is a GET, HEAD, PUT or DELETE answered 502, 503 or 504, but a POST or PATCH"
            + " never is, as GOWA may have done it. The call really happens even in a preview, so"
            + " this node is not safe to simulate.")
public class GowaRequest implements ProcessNode<GowaRequest.Config> {

  static final String NOT_ON_SERVER =
      "The path must start with a single / and stay on the GOWA server (no scheme, no ..,"
          + " no #, no %2f, %5c or \\)";

  static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");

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
              label = "Method",
              kind = FieldKind.SELECT,
              required = true,
              options = {"GET", "POST", "PUT", "PATCH", "DELETE"},
              defaultValue = "\"GET\"",
              help = "The HTTP method.")
          String method,
      @Field(
              label = "Path",
              kind = FieldKind.TEXT,
              required = true,
              defaultValue = "\"/app/devices\"",
              help =
                  "The path on the GOWA server, after the base URL, starting with /, for example"
                      + " /send/schedules or /user/info?phone={{payload.phone}}. Values of"
                      + " {{path}} are encoded as one piece (a value holding / is refused, as %2f"
                      + " is); a path taken from the Modcron message needs {{{payload.path}}}, and"
                      + " a field that is only a placeholder must still give /...",
              templates = true)
          String path,
      @Field(
              label = "Query",
              kind = FieldKind.KEY_VALUE,
              help = "Query parameters. The values may use {{path}}; empty values are left out.",
              templates = true)
          Map<String, String> query,
      @Field(
              label = "Body",
              kind = FieldKind.SELECT,
              options = {"none", "json", "multipart"},
              defaultValue = "\"none\"",
              help =
                  "What to send as the body: none, JSON, or a multipart form (text fields and"
                      + " files from attachments), as GOWA's upload calls take.")
          String bodyType,
      @Field(
              label = "JSON body",
              kind = FieldKind.MULTILINE,
              showWhen = "bodyType=json",
              help = "The JSON to send. May use {{path}}.",
              templates = true)
          String json,
      @Field(
              label = "Form fields",
              kind = FieldKind.KEY_VALUE,
              showWhen = "bodyType=multipart",
              help = "Text fields of the multipart form: name and value. Values may use {{path}}.",
              templates = true)
          Map<String, String> formFields,
      @Field(
              label = "Form files",
              kind = FieldKind.KEY_VALUE,
              showWhen = "bodyType=multipart",
              help =
                  "Files of the multipart form: the form field's name (such as avatar) and the"
                      + " name of the Modcron message's attachment to send in it. Values may use"
                      + " {{path}}.",
              templates = true)
          Map<String, String> formFiles,
      @Field(
              label = "Answer as attachment",
              kind = FieldKind.TEXT,
              help =
                  "Optional. A name: the answer's body is added to the Modcron message as an"
                      + " attachment with this name, for answers that are not JSON (such as"
                      + " /group/participants/export or a file under /statics). Empty expects"
                      + " JSON. May use {{path}}.",
              templates = true)
          String answerAttachment,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help =
                  "Where {status, body} is written. Must be under payload, or the payload itself.")
          String resultPath) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    String method = Support.blank(c.method()) ? "GET" : c.method();
    if (!METHODS.contains(method)) {
      throw new NodeError("Unknown method: " + method);
    }
    String path;
    try {
      path = Support.blank(c.path()) ? "" : Path.renderUrlPath(c.path(), in);
    } catch (IllegalArgumentException e) {
      if (e.getMessage() != null && e.getMessage().startsWith("A path-only URL must start")) {
        throw new NodeError(NOT_ON_SERVER);
      }
      throw new NodeError("Bad path: " + Why.of(e), e);
    }
    if (path.isEmpty()) {
      throw new NodeError("There is no path");
    }
    if (!validPath(path)) {
      throw new NodeError(NOT_ON_SERVER);
    }
    Map<String, String> query = new LinkedHashMap<>();
    if (c.query() != null) {
      for (Map.Entry<String, String> e : c.query().entrySet()) {
        String v = Support.text(e.getValue(), in);
        if (!v.isEmpty()) {
          query.put(e.getKey(), v);
        }
      }
    }
    byte[] body = null;
    String contentType = null;
    switch (Support.blank(c.bodyType()) ? "none" : c.bodyType()) {
      case "json" -> {
        JsonNode json = Support.json(c.json(), in, "The JSON body");
        if (json != null) {
          body = GowaClient.JSON.writeValueAsBytes(json);
          contentType = "application/json";
        }
      }
      case "multipart" -> {
        Multipart form = new Multipart();
        if (c.formFields() != null) {
          for (Map.Entry<String, String> e : c.formFields().entrySet()) {
            form.field(e.getKey(), Support.render(e.getValue(), in));
          }
        }
        if (c.formFiles() != null) {
          for (Map.Entry<String, String> e : c.formFiles().entrySet()) {
            Attachment a =
                Support.attachment(in, Support.required(e.getValue(), in, "attachment name"));
            form.file(e.getKey(), a.name(), a.contentType(), a.copyBytes());
          }
        }
        body = form.body();
        contentType = form.contentType();
      }
      case "none" -> {}
      default -> throw new NodeError("Body must be none, json or multipart");
    }
    String asAttachment = Support.text(c.answerAttachment(), in);
    GowaClient gowa = GowaClients.of(host, c.service(), c.device(), in);
    try {
      if (!asAttachment.isEmpty()) {
        // The answer is read into working memory reserved for it first, and attached from there.
        try (Downloads file =
            new Downloads(host.memory(), host.simulating())) {
          GowaClient.Raw raw = gowa.download(method, path, query, body, contentType, file);
          ObjectNode result = Support.F.objectNode();
          result.put("status", raw.status());
          result.put("contentType", raw.contentType());
          result.put("size", raw.body().length);
          result.put("attachment", asAttachment);
          Message out = file.attach(in, asAttachment, raw.contentType(), raw.body());
          return Outputs.to("out", Support.write(out, c.resultPath(), result));
        }
      }
      GowaClient.Raw raw = gowa.raw(method, path, query, body, contentType);
      ObjectNode result = Support.F.objectNode();
      result.put("status", raw.status());
      try {
        result.set("body", raw.json());
      } catch (RuntimeException e) {
        if (Json.isTooDeep(e)) {
          throw new NodeError("GOWA's answer is " + Json.TOO_DEEP_TEXT, e);
        }
        throw new NodeError("GOWA's answer is not JSON (set Answer as attachment to keep it)");
      }
      return Outputs.to("out", Support.write(in, c.resultPath(), result));
    } catch (GowaException e) {
      throw Support.fail(e);
    }
  }

  static boolean validPath(String path) {
    return GowaClient.onServer(path);
  }

  @Override
  public boolean skipsTlsChecks(Config c, com.modcron.node.ServiceView services) {
    return GowaService.skipsTlsChecks(services, c.service());
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    Support.checkService(c.service(), problems);
    if (Support.blank(c.method()) || !METHODS.contains(c.method())) {
      problems.add(Problem.error("method", "Choose a method."));
    }
    if (Support.blank(c.path())) {
      problems.add(Problem.error("path", "A path is required."));
    } else if (c.path().indexOf('{') < 0 && !validPath(c.path().strip())) {
      problems.add(
          Problem.error("path", "Start with a single / and give no scheme, no .. and no #."));
    } else {
      Path.checkUrlPathTemplate(c.path()).forEach(t -> problems.add(Problem.error("path", t)));
    }
    Support.checkTemplate("device", c.device(), problems);
    Support.checkTemplate("json", c.json(), problems);
    Support.checkTemplate("answerAttachment", c.answerAttachment(), problems);
    for (var m :
        new Object[][] {
          {"query", c.query()}, {"formFields", c.formFields()}, {"formFiles", c.formFiles()}
        }) {
      @SuppressWarnings("unchecked")
      Map<String, String> map = (Map<String, String>) m[1];
      if (map != null) {
        for (String v : map.values()) {
          Support.checkTemplate((String) m[0], v, problems);
        }
      }
    }
    Support.checkResultPath(c.resultPath(), problems);
    return problems;
  }
}
