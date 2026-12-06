// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

/** Help texts the node types share. */
final class Help {
  private Help() {}

  static final String SERVICE =
      "The GOWA server to use. Create a GOWA server service under Services: it holds the base"
          + " URL, the Basic auth user and password and the default device. Nodes hold no"
          + " credentials.";

  static final String DEVICE =
      "Optional. The GOWA device to act as (one logged-in WhatsApp account on the GOWA server),"
          + " sent as X-Device-Id. Empty uses the service's default device id. May use {{path}},"
          + " for example {{payload.session_id}} to act as the device a WhatsApp In event came"
          + " from.";

  static final String RESULT_PATH =
      "Where the result is written: GOWA's results for this call (or {ok: true, message} when"
          + " GOWA gives none). Must be under payload, or the payload itself.";

  static final String CHAT =
      "The chat: a phone number with country code and no + (6289685028129), or a JID such as"
          + " 6289685028129@s.whatsapp.net or a group's 120363...@g.us. GOWA calls this field"
          + " phone. The default is the chat of the WhatsApp message that a WhatsApp In node put"
          + " in the payload. May use {{path}}.";

  static final String WHATSAPP_MESSAGE_ID =
      "The id of the WhatsApp message, such as 3EB0C127D7BACC83D6A1. The default is the id of"
          + " the WhatsApp message that a WhatsApp In node put in the payload. May use {{path}}.";

  static final String GROUP =
      "The group's JID, such as 120363025246125486@g.us. The default is the chat of the WhatsApp"
          + " message that a WhatsApp In node put in the payload. May use {{path}}.";

  static final String PARTICIPANTS =
      "The participants: phone numbers with country code (6289685028129) or JIDs, one per entry."
          + " Each entry may use {{path}}; an entry that is exactly one {{path}} holding a JSON"
          + " array adds each of its values.";

  static final String ERRORS =
      " Anything GOWA refuses goes to the error output as 'GOWA answered <status> <code>:"
          + " <message>'; so do a missing service, a field this operation needs left empty, a bad"
          + " {{path}}, an answer that is not JSON or is larger than 10 MB, and a GOWA server that"
          + " cannot be reached or does not answer within 120 seconds. A throttled call (429) is"
          + " tried again, five tries in all, after the wait GOWA asks for or 1, 2, 4 ... seconds"
          + " (at most 60). A 502, 503 or 504 is tried again only for a read (GET); a send, a group"
          + " change or any other POST is not, because GOWA may already have done it: that error"
          + " says what GOWA answered and that the request may or may not have been carried out, so"
          + " the flow can decide. A timeout or a dropped connection after a POST is reported the"
          + " same way.";
}
