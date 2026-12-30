// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.Context;
import com.modcron.node.ContextFull;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.HttpReply;
import com.modcron.node.HttpRequest;
import com.modcron.node.HttpSource;
import com.modcron.node.NodeType;
import com.modcron.node.Overloaded;
import com.modcron.node.PendingReply;
import com.modcron.node.Problem;
import com.modcron.node.Registration;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

@NodeType(
    id = "whatsapp-in",
    takesOutsideInput = true,
    name = "WhatsApp In",
    category = "whatsapp",
    icon = "brand-whatsapp",
    description =
        "Sends one Modcron message into the flow for each event a GOWA server posts to its webhook:"
            + " an incoming WhatsApp message, a reaction, a receipt, a group change and so on. Set"
            + " GOWA's webhook to <server>/hooks/<namespace id><path> (see the README) and its"
            + " webhook secret to the value of the secret named here. Every request must carry"
            + " GOWA's signature (X-Hub-Signature-256: sha256=<HMAC-SHA256 of the body>); a missing"
            + " or wrong signature is answered 401 and sends nothing, with a warning in the node log at"
            + " most once a minute. The payload is GOWA's event"
            + " as it arrives, {event, device_id, session_id, payload}. Note the double payload:"
            + " the event name is at payload.event, and the WhatsApp message itself is under"
            + " payload.payload, so its id is payload.payload.id, its chat payload.payload.chat_id,"
            + " its sender payload.payload.from and its text payload.payload.body. The tag is the"
            + " event name, such as 'message'. Events not in Events, WhatsApp messages the device's"
            + " own account sent (when Ignore my own WhatsApp messages is on) and events of other"
            + " devices (when Device is set) are answered 200 and dropped. A body that is not a"
            + " JSON object is answered 400; a disabled trigger answers 503 (also while it is"
            + " reset, restarted after a crash or redeployed, and while it is hard failed until a"
            + " reset: its path is held with Retry-After, never 404), and so does one whose flow is"
            + " backed up (with Retry-After and the code 'flow-busy'; the node log says which"
            + " node), so GOWA sends the event again later. GOWA's signature covers only the body,"
            + " so a captured post could be sent again: an event already seen is answered 200 and"
            + " dropped (the last 1,000 are remembered in the node context: a WhatsApp message by"
            + " its id, any other event by its whole body). With 'Refuse events older than (hours)'"
            + " set, an older event is answered 200 and dropped, raising the node's alarm naming"
            + " it, until the next event that is sent on; off by default, so the events GOWA"
            + " delivers late after an outage all come through. Everything else is answered 200 at"
            + " once, before the flow handles it, so GOWA does not wait or send again. If the"
            + " node's context is full, so that an event cannot be remembered, the event is sent on"
            + " all the same (WhatsApp traffic is never blocked); the node's alarm says 'Replay"
            + " memory not stored: context is full' (and the node log, at most once in ten"
            + " seconds), and a replay of it is still dropped while the node runs. The alarm ends"
            + " when an event is remembered again. A trigger has no error output; it is not safe to"
            + " simulate.")
public class WhatsappIn implements TriggerNode<WhatsappIn.Config> {

  static final String SIGNATURE_HEADER = "X-Hub-Signature-256";

  /** How many events the node remembers, to drop a replay. */
  static final int SEEN_LIMIT = 1000;

  private static final String SEEN_KEY = "seen";

  public record Config(
      @Field(
              label = "Listener",
              kind = FieldKind.LISTENER,
              pathField = "path",
              help =
                  "The HTTP listener for flows that GOWA posts to. Empty or default is the standard"
                      + " listener: the node is then reached at /hooks/<namespace id><path> (the"
                      + " ID, not the name: a rename changes nothing). Any other name is an extra"
                      + " listener of the server (a server setting), where the node is reached at"
                      + " the whole path on that listener's own port.")
          String listener,
      @Field(
              label = "Path",
              kind = FieldKind.TEXT,
              required = true,
              defaultValue = "\"/whatsapp/gowa\"",
              help =
                  "The path GOWA posts to, relative to the namespace, for example /whatsapp/gowa."
                      + " Set <server>/hooks/<namespace id><path> as GOWA's webhook URL"
                      + " (WHATSAPP_WEBHOOK or the device's webhook_url).")
          String path,
      @Field(
              label = "Webhook secret",
              kind = FieldKind.SECRET,
              required = true,
              help =
                  "The name of the secret that holds GOWA's webhook secret"
                      + " (WHATSAPP_WEBHOOK_SECRET, or the device's webhook_secret). Every request"
                      + " is checked against it, and one without a valid signature is answered 401."
                      + " Required: there is no unsigned mode.")
          String secret,
      @Field(
              label = "Events",
              kind = FieldKind.LIST,
              defaultValue = "[\"message\"]",
              help =
                  "The GOWA event types to send on, such as 'message', message.reaction,"
                      + " message.revoked, message.edited, message.ack, message.deleted,"
                      + " chat_presence, presence, group.participants, group.info, group.joined,"
                      + " call.offer or device.logged_out. * sends every event. Others are answered"
                      + " 200 and dropped. Case does not matter. Empty means 'message' only.")
          List<String> events,
      @Field(
              label = "Ignore my own WhatsApp messages",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help =
                  "On drops events whose payload has is_from_me true: WhatsApp messages the"
                      + " device's own account sent, including those your flows send through"
                      + " WhatsApp Send, which would otherwise come back in.")
          Boolean ignoreFromMe,
      @Field(
              label = "Device",
              kind = FieldKind.TEXT,
              help =
                  "Optional. Only events of this GOWA device: compared with the event's device_id"
                      + " (the account's JID, such as 628123456789@s.whatsapp.net) and session_id"
                      + " (the id the device was registered with). Empty sends events of every"
                      + " device.")
          String device,
      @Field(
              label = "Refuse events older than (hours)",
              kind = FieldKind.NUMBER,
              defaultValue = "0",
              help =
                  "0 (the default): off, every event is sent on however late it comes, so the"
                      + " backlog GOWA delivers after an outage is not lost; the signature and the"
                      + " list of the last 1,000 events already stop a replay of a recent event."
                      + " Above 0: an event older than this is answered 200 and dropped, with the"
                      + " node's alarm naming it and a warn line. Its age is taken from the"
                      + " timestamp at the top of the event when GOWA sends one, else from the"
                      + " WhatsApp message's own time (payload.timestamp), which is when it was"
                      + " sent, not when GOWA delivered it. An event with neither is never refused"
                      + " for its age.")
          Integer maxAgeHours) {}

  private Registration hook;
  private final FlowBusy busy = new FlowBusy();

  @Override
  public void start(TriggerHost<Config> host) {
    Config c = host.config();
    Set<String> events = events(c.events());
    boolean ignoreFromMe = !Boolean.FALSE.equals(c.ignoreFromMe());
    String device = c.device() == null ? "" : c.device().strip();
    java.time.Duration maxAge =
        c.maxAgeHours() == null || c.maxAgeHours() <= 0
            ? null
            : java.time.Duration.ofHours(c.maxAgeHours());
    String secretName = c.secret() == null ? "" : c.secret().strip();
    hook =
        listener(host, c)
            .listen(
                "POST",
                c.path().strip(),
                (request, reply) ->
                    handle(host, request, reply, secretName, events, ignoreFromMe, device, maxAge));
  }

  private void handle(
      TriggerHost<Config> host,
      HttpRequest request,
      PendingReply reply,
      String secretName,
      Set<String> events,
      boolean ignoreFromMe,
      String device,
      java.time.Duration maxAge) {
    String secret = secretName.isEmpty() ? null : host.secret(secretName);
    if (secret == null || secret.isEmpty()) {
      host.log().warn("Refused a webhook call: the webhook secret " + secretName + " is not set");
      reply.send(HttpReply.text(401, "signature cannot be checked"));
      return;
    }
    byte[] body = request.body() == null ? new byte[0] : request.body();
    if (!signed(body, request.header(SIGNATURE_HEADER), secret)) {
      warnUnsigned(host, secretName);
      reply.send(HttpReply.text(401, "missing or wrong signature"));
      return;
    }
    JsonNode event;
    try {
      event = GowaClient.JSON.readTree(body);
    } catch (RuntimeException e) {
      if (Json.isTooDeep(e)) {
        reply.send(HttpReply.text(400, "The body is " + Json.TOO_DEEP_TEXT + "."));
        return;
      }
      reply.send(HttpReply.text(400, "not JSON"));
      return;
    }
    if (event == null || !event.isObject()) {
      reply.send(HttpReply.text(400, "not a JSON object"));
      return;
    }
    String name = event.path("event").asString("");
    if (!events.contains("*") && !events.contains(name.toLowerCase(Locale.ROOT))) {
      reply.send(HttpReply.text(200, "ignored"));
      return;
    }
    if (ignoreFromMe && event.path("payload").path("is_from_me").asBoolean(false)) {
      reply.send(HttpReply.text(200, "ignored"));
      return;
    }
    if (!device.isEmpty()
        && !device.equals(event.path("device_id").asString(""))
        && !device.equals(event.path("session_id").asString(""))) {
      reply.send(HttpReply.text(200, "ignored"));
      return;
    }
    java.time.Instant sent = maxAge == null ? null : timestamp(event);
    if (sent != null && sent.isBefore(host.now().minus(maxAge))) {
      String id = event.path("payload").path("id").asString("");
      String text =
          "Dropped "
              + (name.isEmpty() ? "an event" : "a '" + name + "' event")
              + (id.isEmpty() ? "" : " " + id)
              + " from "
              + sent
              + ": older than "
              + maxAge.toHours()
              + " hours (Refuse events older than). It is not sent on.";
      host.alarm(text);
      host.log().warn(text);
      reply.send(HttpReply.text(200, "too old"));
      return;
    }
    String key = eventKey(event, name, body);
    boolean fresh;
    try {
      fresh = remember(host, key);
      if (replayAlarm) {
        replayAlarm = false;
        clearReplayAlarm(host);
      }
    } catch (ContextFull e) {
      // Never block WhatsApp traffic because context is full: the event is sent on all the same,
      // noted in memory so a replay while the node runs is still dropped, and the node says so.
      fresh = notStored(host, key, e);
    }
    if (!fresh) {
      host.log().debug("Dropped an event that was already seen");
      reply.send(HttpReply.text(200, "duplicate"));
      return;
    }
    try {
      host.emit("out", host.newMessage(event).withTags(name.isEmpty() ? Set.of() : Set.of(name)));
      if (maxAge != null && !replayAlarm) {
        host.clearAlarm(); // an event sent on ends the alarm of one dropped for its age
      }
      reply.send(HttpReply.text(200, "ok"));
    } catch (Overloaded e) {
      forget(host, key); // as below: GOWA sends it again later, and that one is not a duplicate
      reply.send(busy.answer(host.log(), e));
    } catch (TriggerDisabled e) {
      forget(host, key); // GOWA is told 503 and sends it again: that one must not be a duplicate
      reply.send(HttpReply.text(503, "this trigger is disabled"));
    }
  }

  /** At most one warn line in this long for calls refused for their signature. */
  private static final java.time.Duration UNSIGNED_WARN_EVERY = java.time.Duration.ofMinutes(1);

  private java.time.Instant unsignedWarned; // guarded by this
  private int unsignedUnsaid; // guarded by this

  /**
   * Says that a call was refused for its signature, so a wrong shared secret is seen. Anyone who
   * reaches the listener can make such calls, so the lines are limited; the rest are counted into
   * the next one. Neither the secret nor the signature is written.
   */
  private void warnUnsigned(TriggerHost<Config> host, String secretName) {
    int unsaid;
    synchronized (this) {
      java.time.Instant now = host.now();
      if (unsignedWarned != null
          && !now.isBefore(unsignedWarned) // a clock set back does not silence the warning
          && now.isBefore(unsignedWarned.plus(UNSIGNED_WARN_EVERY))) {
        unsignedUnsaid++;
        return;
      }
      unsignedWarned = now;
      unsaid = unsignedUnsaid;
      unsignedUnsaid = 0;
    }
    host.log()
        .warn(
            "Refused a webhook call with a missing or wrong signature (answered 401). GOWA's"
                + " webhook secret must be the value of the secret "
                + secretName
                + (unsaid == 0 ? "" : " (" + unsaid + " more refused since the last such line)"));
  }

  /**
   * What identifies an event: a WhatsApp message by its event, device and message id; any other
   * event (a receipt, a reaction, which may repeat a message id) by a hash of its whole body. The
   * signature covers the body, so an exact replay has the same body. Hashed and shortened, to keep
   * the remembered list small.
   */
  static String eventKey(JsonNode event, String name, byte[] body) {
    String id = event.path("payload").path("id").asString("");
    String basis =
        name.equals("message") && !id.isEmpty()
            ? "id|" + name + "|" + event.path("device_id").asString("") + "|" + id
            : "body|" + HexFormat.of().formatHex(sha256(body));
    return HexFormat.of()
        .formatHex(sha256(basis.getBytes(StandardCharsets.UTF_8)))
        .substring(0, 32);
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The time of the event: a timestamp at its top level when GOWA sends one, else the WhatsApp
   * message's payload.timestamp; null if there is none that can be read.
   */
  static java.time.Instant timestamp(JsonNode event) {
    JsonNode t = event.path("timestamp");
    if (t.isMissingNode() || t.isNull()) {
      t = event.path("payload").path("timestamp");
    }
    try {
      if (t.isNumber()) {
        double v = t.doubleValue();
        return v <= 0
            ? null
            : v > 1e11
                ? java.time.Instant.ofEpochMilli((long) v)
                : java.time.Instant.ofEpochSecond((long) v);
      }
      if (t.isString() && !t.asString().isBlank()) {
        String text = t.asString().strip();
        if (text.matches("\\d+")) {
          long v = Long.parseLong(text);
          return v > 100_000_000_000L
              ? java.time.Instant.ofEpochMilli(v)
              : java.time.Instant.ofEpochSecond(v);
        }
        return java.time.OffsetDateTime.parse(text).toInstant();
      }
    } catch (RuntimeException e) {
      // Not a time we understand: no age check.
    }
    return null;
  }

  /**
   * Keys of events sent on while the context refused to remember them: in memory only, at most
   * {@link #SEEN_LIMIT}, so a replay while the node runs is still dropped.
   */
  private final Set<String> unsaved = java.util.Collections.synchronizedSet(new LinkedHashSet<>());

  /** The node's alarm says the replay memory is not stored. */
  private volatile boolean replayAlarm;

  private long lastWarned;
  private int unwarned;

  /**
   * The event could not be remembered: the alarm and a warn line say so (at most one line in ten
   * seconds, with the count in between), and it is sent on.
   *
   * @return whether to send it on: false if it is a replay of one noted in memory
   */
  private boolean notStored(TriggerHost<Config> host, String key, ContextFull e) {
    boolean fresh = unsaved.add(key);
    synchronized (unsaved) {
      while (unsaved.size() > SEEN_LIMIT) {
        unsaved.remove(unsaved.iterator().next());
      }
    }
    String text =
        "Replay memory not stored: context is full. Events are sent on all the same, but one that"
            + " GOWA sends again may be sent on twice until room is freed in the context (or"
            + " modcron.context.memory is raised). "
            + Why.of(e);
    try {
      host.alarm(text);
    } catch (TriggerDisabled stale) {
      // the emit that follows is refused as well, and answered 503
    }
    replayAlarm = true;
    long now = System.nanoTime();
    boolean warn;
    int more;
    synchronized (this) {
      warn =
          lastWarned == 0 || now - lastWarned >= java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
      more = unwarned;
      if (warn) {
        lastWarned = now;
        unwarned = 0;
      } else {
        unwarned++;
      }
    }
    if (warn) {
      host.log().warn(text + (more == 0 ? "" : " (" + more + " more events since the last line)"));
    }
    return fresh;
  }

  /** Room again: the alarm of the replay memory ends. */
  private void clearReplayAlarm(TriggerHost<Config> host) {
    // The events sent while it was refused are written now; any that still cannot be stays in
    // memory, and the alarm with it.
    java.util.List<String> pending;
    synchronized (unsaved) {
      pending = new java.util.ArrayList<>(unsaved);
    }
    for (String k : pending) {
      try {
        store(host, k);
        unsaved.remove(k);
      } catch (ContextFull e) {
        replayAlarm = true;
        return;
      }
    }
    try {
      host.clearAlarm();
    } catch (TriggerDisabled stale) {
      // stale: nothing to clear
    }
  }

  /** Remembers the key; false if it was already remembered (a replay). The last 1,000 are kept. */
  private boolean remember(TriggerHost<Config> host, String key) {
    if (unsaved.contains(key)) {
      return false; // a replay of an event whose note the context refused
    }
    return store(host, key);
  }

  private boolean store(TriggerHost<Config> host, String key) {
    java.util.concurrent.atomic.AtomicBoolean fresh =
        new java.util.concurrent.atomic.AtomicBoolean();
    host.context(Context.Level.NODE)
        .update(
            SEEN_KEY,
            old -> {
              fresh.set(true);
              ArrayNode list = GowaClient.JSON.createArrayNode();
              if (old != null && old.isArray()) {
                for (JsonNode k : old) {
                  if (key.equals(k.asString(""))) {
                    fresh.set(false);
                    return old;
                  }
                }
                int skip = Math.max(0, old.size() - (SEEN_LIMIT - 1));
                for (int i = skip; i < old.size(); i++) {
                  list.add(old.get(i));
                }
              }
              list.add(key);
              return list;
            });
    return fresh.get();
  }

  private void forget(TriggerHost<Config> host, String key) {
    unsaved.remove(key);
    host.context(Context.Level.NODE)
        .update(
            SEEN_KEY,
            old -> {
              if (old == null || !old.isArray()) {
                return old;
              }
              ArrayNode list = GowaClient.JSON.createArrayNode();
              for (JsonNode k : old) {
                if (!key.equals(k.asString(""))) {
                  list.add(k);
                }
              }
              return list;
            });
  }

  /**
   * Whether the header is {@code sha256=<hex>} of the HMAC-SHA256 of the body with the secret. The
   * prefix and the hex digits may be in either case. Compared in constant time on the bytes.
   */
  static boolean signed(byte[] body, String header, String secret) {
    if (header == null) {
      return false;
    }
    String h = header.strip();
    if (h.length() < 7 || !h.substring(0, 7).equalsIgnoreCase("sha256=")) {
      return false;
    }
    byte[] given;
    try {
      given = HexFormat.of().parseHex(h.substring(7));
    } catch (IllegalArgumentException e) {
      return false;
    }
    byte[] expected;
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      expected = mac.doFinal(body);
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      return false;
    }
    return MessageDigest.isEqual(expected, given);
  }

  static Set<String> events(List<String> configured) {
    Set<String> out = new LinkedHashSet<>();
    if (configured != null) {
      for (String e : configured) {
        if (e != null && !e.isBlank()) {
          out.add(e.strip().toLowerCase(Locale.ROOT));
        }
      }
    }
    if (out.isEmpty()) {
      out.add("message");
    }
    return out;
  }

  private static HttpSource listener(TriggerHost<Config> host, Config c) {
    String name = c.listener() == null ? "" : c.listener().strip();
    return name.isEmpty() || name.equals("default") ? host.http() : host.http(name);
  }

  @Override
  public void stop(TriggerHost<Config> host) {
    if (hook != null) {
      hook.close();
      hook = null;
    }
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.path()) || !c.path().strip().startsWith("/")) {
      problems.add(Problem.error("path", "A path starting with / is required."));
    }
    if (Support.blank(c.secret())) {
      problems.add(
          Problem.error(
              "secret", "Name the secret that holds GOWA's webhook secret: it is required."));
    } else if (!draft.secretExists(c.secret().strip())) {
      problems.add(Problem.warning("secret", "There is no secret with this name yet."));
    }
    return problems;
  }
}
