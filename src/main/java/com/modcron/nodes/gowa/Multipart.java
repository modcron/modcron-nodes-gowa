// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** A multipart/form-data body, built in memory. */
final class Multipart {
  private final String boundary = "modcron-" + UUID.randomUUID();
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private boolean empty = true;
  private byte[] body;

  /** A text field. */
  Multipart field(String name, String value) {
    part("Content-Disposition: form-data; name=\"" + quote(name) + "\"\r\n");
    write(value.getBytes(StandardCharsets.UTF_8));
    return this;
  }

  /** A file field. */
  Multipart file(String name, String filename, String contentType, byte[] data) {
    part(
        "Content-Disposition: form-data; name=\""
            + quote(name)
            + "\"; filename=\""
            + quote(filename)
            + "\"\r\nContent-Type: "
            + (contentType == null || contentType.isBlank()
                ? "application/octet-stream"
                : contentType.replaceAll("[\r\n]", ""))
            + "\r\n");
    write(data);
    return this;
  }

  boolean isEmpty() {
    return empty;
  }

  String contentType() {
    return "multipart/form-data; boundary=" + boundary;
  }

  /** The whole body, closing boundary included. Finishes the form: add nothing after it. */
  byte[] body() {
    if (body == null) {
      out.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
      body = out.toByteArray();
    }
    return body;
  }

  private void part(String headers) {
    if (body != null) {
      throw new IllegalStateException("The form is finished");
    }
    empty = false;
    out.writeBytes(("--" + boundary + "\r\n" + headers + "\r\n").getBytes(StandardCharsets.UTF_8));
  }

  private void write(byte[] data) {
    out.writeBytes(data);
    out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
  }

  /** Field and file names go between quotes: no quotes, backslashes or line breaks in them. */
  private static String quote(String s) {
    return s.replaceAll("[\"\\\\\r\n]", "_");
  }
}
