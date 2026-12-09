// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * at once, a burst of 1,000 requests for 1,000 different places (the cache fills and gives way)
 * and answers at and over the largest the node reads, end in a result or a refusal in words, never
 * an exit.
 */
class LimitTest {

  @Test
  void aBurstOf1000PlacesAndTheLargestAnswersAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
