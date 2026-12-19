// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gowa;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), the
 * files GOWA nodes put on the message as attachments (GOWA Request's answer as attachment, WhatsApp
 * Message's download): a file of the 50 MB a download may be, alone and two at once, ends in the
 * file or in words, never an exit; one of 30 MB is delivered whole. Each runs in a JVM of its own
 * ({@link DownloadsAtTheLimit}), on the image's collector for that heap.
 */
class LimitTest {
  @Test
  void oneRequestAnswerOfFiftyMegabytesAsAnAttachmentOnA128MbHeapEndsInTheFileOrWords()
      throws Exception {
    run("request", "a", "either");
  }

  @Test
  void twoRequestAnswersOfFiftyMegabytesAsAttachmentsAtOnceOnA128MbHeapEndInTheFileOrWords()
      throws Exception {
    run("request", "a,b", "either");
  }

  @Test
  void twoPostAnswersOfFiftyMegabytesAsAttachmentsAtOnceOnA128MbHeapEndInTheFileOrWords()
      throws Exception {
    run("request-post", "a,b", "either");
  }

  @Test
  void aRequestAnswerOfThirtyMegabytesAsAnAttachmentOnA128MbHeapIsTheFile() throws Exception {
    run("request", "a", "file", "30");
  }

  @Test
  void oneMediaDownloadOfFiftyMegabytesOnA128MbHeapEndsInTheFileOrWords() throws Exception {
    run("media", "a", "either");
  }

  @Test
  void twoMediaDownloadsOfFiftyMegabytesAtOnceOnA128MbHeapEndInTheFileOrWords()
      throws Exception {
    run("media", "a,b", "either");
  }

  @Test
  void twoMediaDownloadsOfThirtyMegabytesAtOnceOnA128MbHeapEndInTheFileOrWords()
      throws Exception {
    run("media", "a,b", "either", "30");
  }

  @Test
  void aMediaDownloadOfThirtyMegabytesOnA128MbHeapIsTheFile() throws Exception {
    run("media", "a", "file", "30");
  }

  static void run(String... args) throws Exception {
    SmallHeap.Result r = SmallHeap.run(DownloadsAtTheLimit.class, args);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
