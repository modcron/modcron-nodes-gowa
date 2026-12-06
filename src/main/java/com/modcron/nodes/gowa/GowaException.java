// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

/**
 * An error answer from a GOWA server: the HTTP status, GOWA's {@code code} (a word such as
 * AVATAR_NOT_SET, or the status again) and its {@code message}.
 */
final class GowaException extends Exception {
  private final int status;
  private final String code;

  GowaException(int status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code == null ? "" : code;
  }

  int status() {
    return status;
  }

  String code() {
    return code;
  }

  /** Text for the error record: {@code GOWA answered <status> <code>: <message>}. */
  String describe() {
    return "GOWA answered " + status + (code.isEmpty() ? "" : " " + code) + ": " + getMessage();
  }
}
