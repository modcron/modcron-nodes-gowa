// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.Attachment;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Small helpers the GOWA nodes share. */
final class Support {
  private Support() {}

  static final JsonNodeFactory F = JsonNodeFactory.instance;

  static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** Renders {{path}} in a field and trims it; null and blank give "". */
  static String text(String template, Message in) throws NodeError {
    if (blank(template)) {
      return "";
    }
    try {
      return Path.render(template, in).strip();
    } catch (IllegalArgumentException e) {
      throw new NodeError("Bad path in a field: " + e.getMessage(), e);
    }
  }

  /** Renders {{path}} in a field without trimming it (for the text of a WhatsApp message). */
  static String render(String template, Message in) throws NodeError {
    if (template == null) {
      return "";
    }
    try {
      return Path.render(template, in);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Bad path in a field: " + e.getMessage(), e);
    }
  }

  /** Renders a field that must not be empty. */
  static String required(String template, Message in, String what) throws NodeError {
    String t = text(template, in);
    if (t.isEmpty()) {
      throw new NodeError("There is no " + what);
    }
    return t;
  }

  /** A path segment such as a JID or an id, encoded. */
  static String enc(String segment) {
    return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /** Writes a result at the result path (the payload by default). */
  static Message write(Message in, String resultPath, JsonNode result) throws NodeError {
    try {
      return Path.parse(blank(resultPath) ? "payload" : resultPath).write(in, result);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Cannot write the result: " + e.getMessage(), e);
    }
  }

  /** A query from name/value pairs; empty values are left out. */
  static Map<String, String> query(String... pairs) {
    Map<String, String> q = new LinkedHashMap<>();
    for (int i = 0; i + 1 < pairs.length; i += 2) {
      if (!blank(pairs[i + 1])) {
        q.put(pairs[i], pairs[i + 1]);
      }
    }
    return q;
  }

  /** Parses a JSON value given in a field (after {{path}} rendering); null if it is empty. */
  static JsonNode json(String template, Message in, String what) throws NodeError {
    String t = text(template, in);
    if (t.isEmpty()) {
      return null;
    }
    try {
      return GowaClient.JSON.readTree(t);
    } catch (tools.jackson.core.JacksonException e) {
      throw new NodeError(what + " is not valid JSON: " + e.getOriginalMessage(), e);
    }
  }

  /**
   * A list field with each entry rendered; blank entries are dropped. An entry that is exactly one
   * {{path}} whose value is a JSON array adds each of the array's values.
   */
  static List<String> texts(List<String> entries, Message in) throws NodeError {
    List<String> out = new ArrayList<>();
    if (entries == null) {
      return out;
    }
    for (String raw : entries) {
      if (raw == null) {
        continue;
      }
      String r = raw.strip();
      if (r.startsWith("{{") && r.endsWith("}}") && r.indexOf("{{", 2) < 0) {
        JsonNode v;
        try {
          v = Path.parse(r.substring(2, r.length() - 2).strip()).read(in);
        } catch (IllegalArgumentException e) {
          throw new NodeError("Bad path in a field: " + e.getMessage(), e);
        }
        if (v != null && v.isArray()) {
          for (JsonNode item : v) {
            String s = item.isString() ? item.asString().strip() : item.toString();
            if (!s.isEmpty() && !item.isNull()) {
              out.add(s);
            }
          }
          continue;
        }
      }
      String t = text(raw, in);
      if (!t.isEmpty()) {
        out.add(t);
      }
    }
    return out;
  }

  static ArrayNode array(List<String> values) {
    ArrayNode a = F.arrayNode();
    values.forEach(a::add);
    return a;
  }

  /** The attachment of the Modcron message with this name. */
  static Attachment attachment(Message in, String name) throws NodeError {
    Attachment a = in.attachments().get(name);
    if (a == null) {
      throw new NodeError("The Modcron message has no attachment named " + name);
    }
    return a;
  }

  /** Turns a GOWA error into a NodeError with the status, code and message. */
  static NodeError fail(GowaException e) {
    return new NodeError(e.describe(), e);
  }

  /** An object with the given fields; null values are left out. */
  static ObjectNode object(Object... pairs) {
    ObjectNode o = F.objectNode();
    for (int i = 0; i + 1 < pairs.length; i += 2) {
      String k = (String) pairs[i];
      Object v = pairs[i + 1];
      switch (v) {
        case null -> {}
        case String s -> o.put(k, s);
        case Boolean b -> o.put(k, b);
        case Integer n -> o.put(k, n);
        case Long n -> o.put(k, n);
        case JsonNode n -> o.set(k, n);
        default -> o.put(k, v.toString());
      }
    }
    return o;
  }

  static void checkTemplate(String field, String t, List<Problem> problems) {
    Paths.checkTemplate(field, t, problems);
  }

  static void checkTemplates(String field, List<String> list, List<Problem> problems) {
    if (list != null) {
      for (String t : list) {
        Paths.checkTemplate(field, t, problems);
      }
    }
  }

  static void checkService(String service, List<Problem> problems) {
    if (blank(service)) {
      problems.add(Problem.error("service", "Choose a GOWA server service."));
    }
  }

  static void checkResultPath(String resultPath, List<Problem> problems) {
    if (!blank(resultPath)) {
      if (!Path.isValid(resultPath)) {
        problems.add(Problem.error("resultPath", "Not a valid path."));
      } else if (!Path.parse(resultPath).root().equals("payload")) {
        problems.add(Problem.error("resultPath", "The result can only be written under payload."));
      }
    }
  }

  /** An error on a field that this operation needs. */
  static void need(String field, String value, String what, List<Problem> problems) {
    if (blank(value)) {
      problems.add(Problem.error(field, "This operation needs " + what + "."));
    }
  }
}
