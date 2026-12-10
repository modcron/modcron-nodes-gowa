// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.time.Duration;

/**
 * Makes the {@link GowaClient} of a node from its service field and its optional device id. The
 * service (type {@code gowa}) holds the address, the Basic auth user and password, and the default
 * device.
 */
final class GowaClients {
  private GowaClients() {}

  /**
   * Replaces how the client waits between tries; null (always, outside tests) waits with {@code
   * host.sleep}, which the engine can end (reset, deploy, stop) and which does not count towards
   * the time limit per message. Never Thread.sleep in a processing node.
   */
  static volatile GowaClient.Sleeper sleeper = null;

  /** How long one call may take. */
  static final Duration TIMEOUT = Duration.ofSeconds(120);

  /**
   * The client for a node: the service it names, and the device from the node's Device id field
   * ({{path}} rendered on the Modcron message) or else the service's default device.
   */
  static GowaClient of(NodeHost<?> host, String service, String deviceField, Message in)
      throws NodeError {
    if (Support.blank(service)) {
      throw new NodeError("No GOWA service is chosen");
    }
    GowaService svc = host.service(service.strip(), GowaService.class);
    if (svc == null || Support.blank(svc.url())) {
      throw new NodeError("The GOWA service " + service.strip() + " has no base URL");
    }
    String device = Support.text(deviceField, in);
    if (device.isEmpty()) {
      device = svc.deviceId() == null ? "" : svc.deviceId().strip();
    }
    GowaClient.Sleeper wait =
        sleeper != null ? sleeper : millis -> host.sleep(Duration.ofMillis(millis));
    return new GowaClient(
        host::httpClient,
        svc.url(),
        svc.username(),
        svc.password(),
        device,
        Boolean.TRUE.equals(svc.skipTlsChecks()),
        TIMEOUT,
        wait);
  }
}
