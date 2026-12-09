// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import com.modcron.node.Configs;
import com.modcron.node.Problem;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of this plugin's types, and the draft checks. */
class CatalogueTest {

  static Engine engine() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(Weather.class, OpenWeatherMapAccount.class)
            .build();
    engine.start();
    return engine;
  }

  @Test
  void theNodeIsDescribedAndEveryFieldHasHelp() {
    Engine engine = engine();
    try {
      NodeTypeInfo t =
          engine.monitor().nodeTypes().stream().filter(n -> n.id().equals("openweathermap")).findFirst().orElseThrow();
      assertThat(t.category()).isEqualTo("openweathermap");
      assertThat(t.description()).contains("Not yet tried against the real OpenWeatherMap");
      var account = t.fields().stream().filter(f -> f.name().equals("account")).findFirst().orElseThrow();
      assertThat(account.kind()).isEqualTo("service");
      assertThat(account.serviceType()).isEqualTo("openweathermap");
      assertThat(account.required()).isTrue();
      for (var f : t.fields()) {
        assertThat(f.label()).as(f.name()).isNotBlank();
        assertThat(f.help()).as(f.name()).isNotBlank();
        if (f.templates()) {
          assertThat(f.help()).as(f.name() + " says {{path}}").contains("{{path}}");
        }
      }
      var language = t.fields().stream().filter(f -> f.name().equals("language")).findFirst().orElseThrow();
      assertThat(language.options()).contains("en", "de", "pt_br", "zh_cn").hasSize(Weather.LANGUAGES.length);
      assertThat(t.id()).isNotEqualTo(t.category() + "-in");
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  @Test
  void theServiceHoldsTheKeyAsASecret() {
    Engine engine = engine();
    try {
      var s =
          engine.monitor().serviceTypes().stream()
              .filter(x -> x.id().equals("openweathermap"))
              .findFirst()
              .orElseThrow();
      assertThat(s.fields()).extracting("name").containsExactly("apiKey", "apiServer");
      assertThat(s.fields().get(0).kind()).isEqualTo("secret");
      assertThat(s.fields().get(0).required()).isTrue();
      assertThat(s.fields().get(1).defaultValue().asString()).isEqualTo(OpenWeatherMapAccount.OPENWEATHERMAP);
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
    assertThat(new OpenWeatherMapAccount(FakeOwm.KEY, null).toString())
        .doesNotContain(FakeOwm.KEY)
        .contains("https://api.openweathermap.org");
  }

  static List<Problem> problems(Map<String, ?> config) {
    return new Weather().validate(Configs.build(Weather.Config.class, config), null);
  }

  @Test
  void theDraftCheckRefusesWhatCannotWork() {
    assertThat(problems(Map.of("account", "a", "city", "London"))).isEmpty();
    assertThat(problems(Map.of("account", "a", "city", "{{payload.city}}"))).isEmpty();
    assertThat(problems(Map.of("account", "a"))).extracting(Problem::field).containsExactly("city");
    assertThat(problems(Map.of("account", "a", "location", "city id", "cityId", "London")))
        .extracting(Problem::field)
        .containsExactly("cityId");
    assertThat(problems(Map.of("account", "a", "location", "city id", "cityId", "{{payload.id}}"))).isEmpty();
    assertThat(
            problems(Map.of("account", "a", "location", "coordinates", "latitude", "95", "longitude", "x")))
        .extracting(Problem::field)
        .containsExactly("latitude", "longitude");
    assertThat(problems(Map.of("account", "a", "location", "coordinates", "latitude", "51.5", "longitude", "-0.12")))
        .isEmpty();
    assertThat(problems(Map.of("account", "a", "city", "x", "units", "kelvin")))
        .extracting(Problem::field)
        .containsExactly("units");
    assertThat(problems(Map.of("account", "a", "city", "x", "language", "xx")))
        .extracting(Problem::field)
        .containsExactly("language");
    assertThat(problems(Map.of("account", "a", "city", "x", "show", "forecast", "forecastHours", 200)))
        .extracting(Problem::field)
        .containsExactly("forecastHours");
    assertThat(
            problems(
                Map.of("account", "a", "city", "x", "show", "forecast", "forecastHours", 72, "source", "One Call only")))
        .anyMatch(p -> p.field().equals("forecastHours") && p.message().contains("48"));
    assertThat(
            problems(Map.of("account", "a", "city", "x", "show", "forecast", "dailyDays", 3, "source", "free endpoints only")))
        .anyMatch(p -> p.field().equals("dailyDays") && p.message().contains("no daily forecast"));
    assertThat(problems(Map.of("account", "a", "city", "x", "cacheSeconds", 7200)))
        .extracting(Problem::field)
        .containsExactly("cacheSeconds");
    assertThat(problems(Map.of("account", "a", "city", "x", "resultPath", "flow.x")))
        .extracting(Problem::field)
        .contains("resultPath");
  }
}
