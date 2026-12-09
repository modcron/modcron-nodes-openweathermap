// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The licence and notice that travel in the jar are the plugin's own and name what is shaded in. */
class LicenceTest {

  @Test
  void theLicenceAndNoticeAreBuiltIntoTheJar() throws Exception {
    Path classes = Path.of("target", "classes", "META-INF");
    String licence = Files.readString(classes.resolve("LICENSE"));
    assertThat(licence).contains("Apache License").contains("Version 2.0");
    String notice = Files.readString(classes.resolve("NOTICE"));
    assertThat(notice)
        .contains("Copyright 2026 Luumo Factory Limited")
        .contains("Modcron plugin kit")
        .contains("Apache License 2.0");
  }
}
