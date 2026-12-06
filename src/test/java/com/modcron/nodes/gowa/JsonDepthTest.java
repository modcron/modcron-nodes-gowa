// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.nodes.gowa.FakeGowa.Reply;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JSON from GOWA nested deeper than 200 levels is refused. */
class JsonDepthTest extends GowaTestBase {
  /** An array nested the given number of levels. */
  static String nested(int levels) {
    return "[".repeat(levels) + "]".repeat(levels);
  }

  @Test
  void anEnvelopeNestedTwoHundredLevelsIsReadAndOneMoreGoesToTheErrorOutput() throws Exception {
    var node = new WhatsappUsers();
    var c = WhatsappChatsGroupsUsersTest.cfg(WhatsappUsers.Config.class, "my-privacy");
    // The envelope is level 1; "results" holds the other levels.
    gowa.on("GET", "/user/my/privacy", Reply.results(nested(199)));
    assertThat(result(node, c, "{}").isArray()).isTrue();
    freshFake();
    gowa.on("GET", "/user/my/privacy", Reply.results(nested(200)));
    assertThat(error(node, c, TestMessage.of("{}")))
        .isEqualTo("GOWA's answer is nested deeper than 200 levels");
  }

  @Test
  void aRequestAnswerNestedTwoHundredLevelsIsKeptAndOneMoreGoesToTheErrorOutput() throws Exception {
    var node = new GowaRequest();
    gowa.on("GET", "/deep", Reply.json(200, nested(200)));
    var ok = result(node, GowaRequestTest.req("path", "/deep"), "{}");
    assertThat(ok.path("body").isArray()).isTrue();
    freshFake();
    gowa.on("GET", "/deep", Reply.json(200, nested(201)));
    assertThat(error(node, GowaRequestTest.req("path", "/deep"), TestMessage.of("{}")))
        .isEqualTo("GOWA's answer is nested deeper than 200 levels");
  }

  @Test
  void theMapperIsTheOneSharedByTheNodes() {
    assertThat(GowaClient.JSON.tokenStreamFactory().streamReadConstraints().getMaxNestingDepth())
        .isEqualTo(200);
    assertThat(Map.of("t", Json.TOO_DEEP_TEXT)).containsEntry("t", "nested deeper than 200 levels");
  }
}
