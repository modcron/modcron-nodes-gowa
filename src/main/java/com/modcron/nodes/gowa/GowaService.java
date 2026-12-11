// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * A GOWA server (go-whatsapp-web-multidevice). It holds every credential the WhatsApp nodes use:
 * the address, the Basic auth user and password, and the default device. A device is GOWA's: one
 * logged-in WhatsApp account on that server.
 */
@ServiceType(
    id = "gowa",
    name = "GOWA server",
    description =
        "A self-hosted GOWA (go-whatsapp-web-multidevice) server, which is logged in to one or more"
            + " WhatsApp accounts (GOWA calls each one a device). The WhatsApp nodes reach WhatsApp"
            + " through it.",
    icon = "brand-whatsapp")
public record GowaService(
    @Field(
            label = "Base URL",
            required = true,
            help =
                "The address of the GOWA server, for example http://gowa.internal:3000. Include"
                    + " GOWA's base path if it has one (APP_BASE_PATH), for example"
                    + " https://example.com/gowa. Put no user or password in it: they have their"
                    + " own fields.")
        String url,
    @Field(
            label = "User",
            help =
                "The Basic auth user GOWA is started with (APP_BASIC_AUTH is user:password). Empty"
                    + " sends no Authorization header (the password is then not used), for a GOWA"
                    + " without Basic auth.")
        String username,
    @Field(
            label = "Password",
            kind = FieldKind.SECRET,
            help =
                "The Basic auth password. Kept in the server's encrypted secrets file; never shown again, never"
                    + " written to a log line, an error or a Modcron message.")
        String password,
    @Field(
            label = "Default device id",
            help =
                "The GOWA device to use when a node gives none: the id the device was registered"
                    + " with in GOWA (POST /devices), sent as the X-Device-Id header. A device is"
                    + " one logged-in WhatsApp account. Empty sends no header, which GOWA accepts"
                    + " when it has exactly one device.")
        String deviceId,
    @Field(
            label = "Skip TLS certificate checks",
            kind = FieldKind.BOOLEAN,
            defaultValue = "false",
            help =
                "Off by default. On accepts any certificate the GOWA server shows, including a"
                    + " self-signed one or one for another host name. Only for a GOWA server on a"
                    + " network you trust: anyone in between could read the password.")
        Boolean skipTlsChecks) {

  /** At the draft check: whether the service a config names skips the certificate checks. */
  static boolean skipsTlsChecks(com.modcron.node.ServiceView services, String name) {
    if (name == null || name.isBlank()) return false;
    GowaService s = services.service(name.strip(), GowaService.class);
    return s != null && Boolean.TRUE.equals(s.skipTlsChecks());
  }

  /** Without the password: for equality checks and anything printed. */
  @Override
  public String toString() {
    return "GowaService[url=" + url + ", username=" + username + ", deviceId=" + deviceId + "]";
  }
}
