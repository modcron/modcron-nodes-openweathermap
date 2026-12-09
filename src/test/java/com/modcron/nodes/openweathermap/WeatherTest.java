// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class WeatherTest {
  FakeOwm owm;

  @BeforeEach
  void fake() throws Exception {
    Cache.SHARED.clear();
    Api.forgetAllRefusals();
    owm = FakeOwm.start();
  }

  @AfterEach
  void close() {
    owm.close();
  }

  static final String LONDON_MSG = "{\"city\":\"London,GB\",\"keep\":1}";

  // ---------------------------------------------------------------- current weather, free endpoints

  @Test
  void currentWeatherByCityNameFromTheFreeEndpoints() {
    try (NodeHarness h =
        owm.node(Map.of("city", "{{payload.city}}", "source", "free endpoints only")).start()) {
      h.send(LONDON_MSG);
      Message out = h.next("out");
      JsonNode w = out.payload().path("weather");
      assertThat(w.path("source").asString()).isEqualTo("free");
      assertThat(w.path("location").path("name").asString()).isEqualTo("London");
      assertThat(w.path("location").path("country").asString()).isEqualTo("GB");
      assertThat(w.path("location").path("id").asLong()).isEqualTo(2643743);
      assertThat(w.path("location").path("latitude").asDouble()).isEqualTo(51.5085);
      JsonNode c = w.path("current");
      assertThat(c.path("temperature").asDouble()).isEqualTo(11.2);
      assertThat(c.path("feelsLike").asDouble()).isEqualTo(10.4);
      assertThat(c.path("humidity").asInt()).isEqualTo(81);
      assertThat(c.path("windSpeed").asDouble()).isEqualTo(4.1);
      assertThat(c.path("cloudiness").asInt()).isEqualTo(75);
      assertThat(c.path("rain").asDouble()).isEqualTo(0.42);
      assertThat(c.path("snow").asDouble()).isZero();
      assertThat(c.path("condition").path("main").asString()).isEqualTo("Rain");
      assertThat(c.path("condition").path("description").asString()).isEqualTo("light rain");
      assertThat(c.path("time").asString()).isEqualTo("2025-12-06T05:46:40Z");
      assertThat(c.path("sunset").asString()).isNotBlank();
      assertThat(w.path("units").path("temperature").asString()).isEqualTo("°C");
      assertThat(w.path("cached").asBoolean()).isFalse();
      assertThat(w.has("forecast")).isFalse();
      assertThat(out.payload().path("keep").asInt()).isEqualTo(1);
      var seen = owm.calls("/data/2.5/weather");
      assertThat(seen).hasSize(1);
      assertThat(seen.getFirst().q("q")).isEqualTo("London,GB");
      assertThat(seen.getFirst().q("units")).isEqualTo("metric");
      assertThat(seen.getFirst().q("lang")).isEqualTo("en");
      assertThat(seen.getFirst().q("appid")).isEqualTo(FakeOwm.KEY);
      assertThat(owm.calls("/data/3.0/onecall")).isEmpty();
    }
  }

  @Test
  void byCityIdAndByCoordinatesAndFixedAndFromTheMessage() {
    try (NodeHarness h =
        owm.node(Map.of("location", "city id", "cityId", "{{payload.id}}", "source", "free endpoints only"))
            .start()) {
      h.send("{\"id\":2988507}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("location").path("name").asString()).isEqualTo("Paris");
      assertThat(owm.calls("/data/2.5/weather").getFirst().q("id")).isEqualTo("2988507");
    }
    try (NodeHarness h =
        owm.node(
                Map.of(
                    "location", "coordinates",
                    "latitude", "{{payload.lat}}",
                    "longitude", "139.69",
                    "units", "imperial",
                    "language", "de",
                    "source", "free endpoints only"))
            .start()) {
      h.send("{\"lat\":35.68}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("location").path("name").asString()).isEqualTo("Tokyo");
      assertThat(w.path("current").path("temperature").asDouble()).isEqualTo(52.16);
      assertThat(w.path("current").path("condition").path("description").asString()).isEqualTo("Leichter Regen");
      assertThat(w.path("units").path("temperature").asString()).isEqualTo("°F");
      assertThat(w.path("units").path("windSpeed").asString()).isEqualTo("mi/h");
      var q = owm.calls("/data/2.5/weather").getLast();
      assertThat(q.q("lat")).isEqualTo("35.68");
      assertThat(q.q("lon")).isEqualTo("139.69");
      assertThat(q.q("units")).isEqualTo("imperial");
      assertThat(q.q("lang")).isEqualTo("de");
    }
  }

  @Test
  void theResultGoesWhereTheResultPathSays() {
    try (NodeHarness h =
        owm.node(Map.of("city", "Paris", "source", "free endpoints only", "resultPath", "payload.a.b"))
            .start()) {
      h.send("{\"x\":1}");
      JsonNode p = h.next("out").payload();
      assertThat(p.path("a").path("b").path("location").path("name").asString()).isEqualTo("Paris");
      assertThat(p.path("x").asInt()).isEqualTo(1);
    }
  }

  // ---------------------------------------------------------------- forecast, free endpoints

  @Test
  void theFreeForecastIsEveryThreeHoursAndAsLongAsAsked() {
    try (NodeHarness h =
        owm.node(
                Map.of(
                    "city", "London",
                    "show", "current and forecast",
                    "forecastHours", 10,
                    "source", "free endpoints only"))
            .start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(owm.calls("/data/2.5/forecast").getFirst().q("cnt")).isEqualTo("4"); // 10 h in 3 h steps
      assertThat(w.path("forecast")).hasSize(4);
      assertThat(w.path("forecastStepHours").asInt()).isEqualTo(3);
      JsonNode f = w.path("forecast").get(1);
      assertThat(f.path("temperature").asDouble()).isEqualTo(11.0);
      assertThat(f.path("precipitationChance").asDouble()).isEqualTo(0.25);
      assertThat(f.path("rain").asDouble()).isZero(); // none in this entry
      assertThat(w.path("forecast").get(0).path("rain").asDouble()).isEqualTo(0.5);
      assertThat(w.path("current").path("temperature").asDouble()).isEqualTo(11.2);
      assertThat(w.path("location").path("name").asString()).isEqualTo("London");
    }
  }

  @Test
  void aForecastOnlyAsksForTheForecastAndTakesItsPlaceFromIt() {
    try (NodeHarness h =
        owm.node(Map.of("city", "Paris", "show", "forecast", "source", "free endpoints only")).start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(owm.calls("/data/2.5/weather")).isEmpty();
      assertThat(w.has("current")).isFalse();
      assertThat(w.path("forecast")).hasSize(8); // 24 hours by default
      assertThat(w.path("location").path("name").asString()).isEqualTo("Paris");
      assertThat(w.path("location").path("utcOffsetSeconds").asInt()).isEqualTo(3600);
    }
  }

  @Test
  void aDailyForecastTheFreeEndpointsCannotGiveIsSaidInTheNotes() {
    try (NodeHarness h =
        owm.node(Map.of("city", "Paris", "show", "forecast", "dailyDays", 3, "source", "automatic"))
            .start()) {
      owm.oneCall.set(false);
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.has("daily")).isFalse();
      assertThat(w.path("notes").toString()).contains("refused this key").contains("no daily forecast");
    }
  }

  // ---------------------------------------------------------------- One Call 3.0

  @Test
  void whereTheKeyAllowsItOneCallIsUsedWithACityNameGeocodedFirst() {
    try (NodeHarness h =
        owm.node(
                Map.of(
                    "city", "London",
                    "show", "current and forecast",
                    "forecastHours", 5,
                    "dailyDays", 2,
                    "units", "metric"))
            .start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("source").asString()).isEqualTo("one-call");
      assertThat(owm.calls("/geo/1.0/direct")).hasSize(1);
      assertThat(owm.calls("/geo/1.0/direct").getFirst().q("q")).isEqualTo("London");
      assertThat(owm.calls("/geo/1.0/direct").getFirst().q("limit")).isEqualTo("1");
      var q = owm.calls("/data/3.0/onecall").getFirst();
      assertThat(q.q("lat")).isEqualTo("51.5085");
      assertThat(q.q("exclude")).isEqualTo("minutely");
      assertThat(w.path("location").path("name").asString()).isEqualTo("London");
      assertThat(w.path("location").path("state").asString()).isEqualTo("England");
      assertThat(w.path("location").path("timezone").asString()).isEqualTo("Europe/London");
      assertThat(w.path("current").path("uvIndex").asDouble()).isEqualTo(0.3);
      assertThat(w.path("current").path("windGust").asDouble()).isEqualTo(7.2);
      assertThat(w.path("forecast")).hasSize(5);
      assertThat(w.path("forecastStepHours").asInt()).isEqualTo(1);
      assertThat(w.path("forecast").get(0).path("rain").asDouble()).isEqualTo(0.2);
      assertThat(w.path("daily")).hasSize(2);
      JsonNode d = w.path("daily").get(0);
      assertThat(d.path("temperature").path("max").asDouble()).isEqualTo(13.0);
      assertThat(d.path("temperature").path("morning").asDouble()).isEqualTo(7.5);
      assertThat(d.path("summary").asString()).startsWith("Expect a day");
      assertThat(d.path("rain").asDouble()).isEqualTo(1.5);
      assertThat(w.path("alerts")).hasSize(1);
      assertThat(w.path("alerts").get(0).path("event").asString()).isEqualTo("Yellow wind warning");
      assertThat(w.path("alerts").get(0).path("start").asString()).endsWith("Z");
      assertThat(w.path("notes")).isEmpty();
    }
  }

  @Test
  void oneCallByCoordinatesNeedsNoGeocodingAndByIdAsksTheCityFirst() {
    try (NodeHarness h =
        owm.node(Map.of("location", "coordinates", "latitude", "48.85", "longitude", "2.35")).start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("source").asString()).isEqualTo("one-call");
      assertThat(owm.calls("/geo/1.0/direct")).isEmpty();
      assertThat(w.path("location").path("latitude").asDouble()).isEqualTo(48.85);
      assertThat(w.has("forecast")).isFalse();
      assertThat(owm.calls("/data/3.0/onecall").getFirst().q("exclude")).isEqualTo("minutely,hourly,daily");
    }
    try (NodeHarness h = owm.node(Map.of("location", "city id", "cityId", "1850147", "show", "forecast")).start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("source").asString()).isEqualTo("one-call");
      assertThat(w.path("location").path("name").asString()).isEqualTo("Tokyo");
      assertThat(owm.calls("/data/3.0/onecall").getLast().q("lat")).isEqualTo("35.6895");
      assertThat(owm.calls("/data/3.0/onecall").getLast().q("exclude")).isEqualTo("minutely,current,daily");
      assertThat(w.path("forecast")).hasSize(24);
    }
  }

  @Test
  void aKeyOneCallRefusesFallsBackToTheFreeEndpointsAndIsNotAskedThereAgainForAnHour() {
    owm.oneCall.set(false);
    try (NodeHarness h = owm.node(Map.of("location", "coordinates", "latitude", "48.85", "longitude", "2.35")).start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("source").asString()).isEqualTo("free");
      assertThat(w.path("notes").toString()).contains("One Call 3.0 refused this key");
      assertThat(w.path("current").path("temperature").asDouble()).isEqualTo(11.2);
      assertThat(owm.calls("/data/3.0/onecall")).hasSize(1);
      assertThat(h.log()).anyMatch(l -> l.contains("refused One Call 3.0"));
      h.advance(Duration.ofMinutes(5));
      h.send("{}");
      h.next("out");
      assertThat(owm.calls("/data/3.0/onecall")).as("not asked again").hasSize(1);
      // an hour on, and the key now has the subscription: One Call is used again
      owm.oneCall.set(true);
      h.advance(Duration.ofMinutes(56));
      h.send("{}");
      assertThat(h.next("out").payload().path("weather").path("source").asString()).isEqualTo("one-call");
    }
  }

  @Test
  void oneCallOnlyWithoutASubscriptionIsAnErrorInWords() {
    owm.oneCall.set(false);
    try (NodeHarness h =
        owm.node(Map.of("location", "coordinates", "latitude", "1", "longitude", "2", "source", "One Call only"))
            .start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).startsWith("OpenWeatherMap answered 401: Please note that using One Call 3.0 requires");
      assertThat(what).contains("choose Source automatic or free endpoints only");
      assertThat(owm.calls("/data/2.5/weather")).isEmpty();
      assertThat(what).doesNotContain(FakeOwm.KEY);
    }
  }

  @Test
  void aCityNobodyKnowsIsSaidInWordsAtTheGeocoder() {
    try (NodeHarness h = owm.node(Map.of("city", "Atlantis")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .isEqualTo("OpenWeatherMap knows no place called 'Atlantis' (try London,GB: the city and a"
              + " country code)");
      assertThat(owm.calls("/data/3.0/onecall")).isEmpty();
    }
  }

  // ---------------------------------------------------------------- errors in words

  @Test
  void whatOpenWeatherMapRefusesGoesToTheErrorOutputInItsWords() {
    try (NodeHarness h = owm.node(Map.of("city", "Atlantis", "source", "free endpoints only")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("OpenWeatherMap answered 404: city not found");
    }
  }

  @Test
  void aWrongKeyIsASignInRefusalAndTheKeyIsInNoTextAnywhere() {
    try (NodeHarness h =
        NodeHarness.of(Weather.class)
            .config(Map.of("account", "owm", "city", "London"))
            .service("owm", new OpenWeatherMapAccount("ffffffffffffffffffffffffffffffff", owm.base()))
            .start()) {
      h.send("{}");
      Message err = h.nextError();
      assertThat(err.error().what())
          .startsWith("OpenWeatherMap answered 401: Invalid API key.")
          .contains("a new key can take a couple of hours");
      assertThat(err.toString()).doesNotContain("ffffffffffffffffffffffffffffffff");
      assertThat(String.join("\n", h.log())).doesNotContain("ffffffffffffffffffffffffffffffff");
    }
  }

  @Test
  void theKeyIsNeverInAnErrorALogLineOrAResult() {
    owm.fake.override("GET", "/data/2.5/weather", s -> Answer.status(500, "boom " + s.q("appid")));
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only")).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("500");
      assertThat(what).doesNotContain(FakeOwm.KEY);
      assertThat(String.join("\n", h.log())).doesNotContain(FakeOwm.KEY);
    }
    owm.fake.clearOverrides();
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only")).start()) {
      h.send("{}");
      assertThat(h.next("out").toString()).doesNotContain(FakeOwm.KEY);
      assertThat(String.join("\n", h.log())).doesNotContain(FakeOwm.KEY);
    }
  }

  @Test
  void a429IsWaitedOutAndTheCallTriedAgain() {
    AtomicInteger calls = new AtomicInteger();
    owm.fake.override(
        "GET",
        "/data/2.5/weather",
        s -> calls.getAndIncrement() == 0 ? FakeOwm.throttled() : owm.weather(s));
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only")).start()) {
      h.send("{}");
      h.next("out");
      assertThat(calls.get()).isEqualTo(2);
      assertThat(h.log()).anyMatch(l -> l.contains("429"));
    }
  }

  @Test
  void aLostConnectionIsTriedAgainAndThenSaidInWords() {
    owm.fake.override("GET", "/data/2.5/weather", s -> Answer.dropped());
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only")).start()) {
      h.send("{}");
      String what = h.next("error", Duration.ofSeconds(90)).error().what();
      assertThat(what).startsWith("The connection to OpenWeatherMap was lost");
      assertThat(owm.calls("/data/2.5/weather").size()).isGreaterThan(1); // a read is safe to repeat
    }
  }

  @Test
  void anAnswerThatIsNotWeatherJsonIsSaidInWords() {
    owm.fake.override("GET", "/data/2.5/weather", s -> Answer.json("<html>maintenance</html>"));
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).containsIgnoringCase("not JSON");
    }
  }

  @Test
  void anAnswerWith200OnTheWireAndAnErrorInCodIsAnError() {
    owm.fake.override(
        "GET", "/data/2.5/weather", s -> Answer.json("{\"cod\":\"404\",\"message\":\"city not found\"}"));
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("404").contains("city not found");
      assertThat(Cache.SHARED.size()).as("an error is never kept").isZero();
    }
  }

  @Test
  void aMissingOrWrongTypedInputIsSaidInWords() {
    try (NodeHarness h = owm.node(Map.of("city", "{{payload.city}}")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).startsWith("There is no city");
    }
    try (NodeHarness h = owm.node(Map.of("location", "city id", "cityId", "{{payload.id}}")).start()) {
      h.send("{\"id\":\"London\"}");
      assertThat(h.nextError().error().what()).isEqualTo("The city id must be a whole number such as 2643743, not 'London'");
    }
    try (NodeHarness h =
        owm.node(Map.of("location", "coordinates", "latitude", "{{payload.lat}}", "longitude", "10")).start()) {
      h.send("{\"lat\":\"north\"}");
      assertThat(h.nextError().error().what()).isEqualTo("The latitude must be a number from -90 to 90, not 'north'");
      h.send("{\"lat\":95}");
      assertThat(h.nextError().error().what()).startsWith("The latitude must be a number from -90 to 90");
    }
    assertThat(owm.count()).isZero();
  }

  @Test
  void aMissingAccountIsSaidInWords() {
    try (NodeHarness h =
        NodeHarness.of(Weather.class)
            .config(Map.of("account", "owm", "city", "London"))
            .service("owm", new OpenWeatherMapAccount("", owm.base()))
            .start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).isEqualTo("The OpenWeatherMap account service 'owm' has no API key");
    }
  }

  // ---------------------------------------------------------------- simulate

  @Test
  void simulatedItAsksOnceAndKeepsNothing() {
    try (NodeHarness h =
        owm.node(Map.of("city", "London", "source", "free endpoints only")).simulating(true).start()) {
      h.send("{}");
      JsonNode w = h.next("out").payload().path("weather");
      assertThat(w.path("simulated").asBoolean()).isTrue();
      assertThat(Cache.SHARED.size()).isZero();
      assertThat(h.log()).anyMatch(l -> l.startsWith("Simulated:"));
    }
  }

  @Test
  void simulatedATrottledCallIsNotWaitedOut() {
    owm.fake.override("GET", "/data/2.5/weather", s -> FakeOwm.throttled());
    try (NodeHarness h =
        owm.node(Map.of("city", "London", "source", "free endpoints only")).simulating(true).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("429").contains("a real run would");
      assertThat(owm.calls("/data/2.5/weather")).hasSize(1);
    }
  }
}
