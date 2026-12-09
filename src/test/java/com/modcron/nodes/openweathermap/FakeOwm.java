// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.FakeService.Seen;
import com.modcron.testing.NodeHarness;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stand-in for OpenWeatherMap on the kit's {@link FakeService}, with the shapes its documentation
 * gives for current weather and the 5 day / 3 hour forecast (/data/2.5), One Call 3.0
 * (/data/3.0/onecall), and direct geocoding (/geo/1.0/direct), and its error answers (a 401 for a
 * wrong key, and for a key without a One Call subscription; a 404 "city not found"; a 429). The
 * real OpenWeatherMap is never called.
 */
final class FakeOwm implements AutoCloseable {
  /** A key of the shape OpenWeatherMap gives (32 hex digits); not a real one. */
  static final String KEY = "0f1e2d3c4b5a69788796a5b4c3d2e1f0";

  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();

  /** A place the stand-in knows. */
  record City(long id, String name, String country, double lat, double lon, int utcOffset) {}

  static final City LONDON = new City(2643743, "London", "GB", 51.5085, -0.1257, 0);
  static final City PARIS = new City(2988507, "Paris", "FR", 48.8534, 2.3488, 3600);
  static final City TOKYO = new City(1850147, "Tokyo", "JP", 35.6895, 139.6917, 32400);

  static final long NOW = 1_765_000_000L; // the stand-in's "now", in seconds

  final FakeService fake;
  /** Whether the key has a One Call 3.0 subscription. */
  final AtomicBoolean oneCall = new AtomicBoolean(true);
  final List<City> cities = List.of(LONDON, PARIS, TOKYO);

  private FakeOwm() throws IOException {
    fake = FakeService.start();
    fake.on("GET", "/data/2.5/weather", this::weather);
    fake.on("GET", "/data/2.5/forecast", this::forecast);
    fake.on("GET", "/data/3.0/onecall", this::oneCall);
    fake.on("GET", "/geo/1.0/direct", this::geo);
  }

  static FakeOwm start() throws IOException {
    return new FakeOwm();
  }

  String base() {
    return fake.base();
  }

  OpenWeatherMapAccount account() {
    return new OpenWeatherMapAccount(KEY, base());
  }

  // ---------------------------------------------------------------- errors

  static Answer error(int status, Object cod, String message) {
    ObjectNode o = F.objectNode();
    if (cod instanceof Integer i) {
      o.put("cod", i);
    } else {
      o.put("cod", String.valueOf(cod));
    }
    o.put("message", message);
    return Answer.status(status, o.toString()).header("Content-Type", "application/json");
  }

  static Answer wrongKey() {
    return error(401, 401, "Invalid API key. Please see https://openweathermap.org/faq#error401 for more info.");
  }

  static Answer noOneCall() {
    return error(
        401,
        401,
        "Please note that using One Call 3.0 requires a separate subscription to the One Call by"
            + " Call plan. Learn more here https://openweathermap.org/price. If you have a valid"
            + " subscription to the One Call by Call plan, but still receive this error, contact"
            + " us at https://home.openweathermap.org/questions");
  }

  static Answer cityNotFound() {
    return error(404, "404", "city not found");
  }

  static Answer throttled() {
    return error(
        429,
        429,
        "Your account is temporary blocked due to exceeding of requests limitation of your"
            + " subscription type. Please choose the proper subscription"
            + " http://openweathermap.org/price");
  }

  private static boolean keyOk(Seen s) {
    return KEY.equals(s.q("appid"));
  }

  // ---------------------------------------------------------------- the answers

  /** The place a request names: q (name, optionally ,CC), id, or the nearest to lat and lon. */
  City find(Seen s) {
    if (s.q("id") != null) {
      return cities.stream().filter(c -> String.valueOf(c.id()).equals(s.q("id"))).findFirst().orElse(null);
    }
    if (s.q("q") != null) {
      String name = s.q("q").split(",")[0].strip();
      return cities.stream().filter(c -> c.name().equalsIgnoreCase(name)).findFirst().orElse(null);
    }
    if (s.q("lat") != null && s.q("lon") != null) {
      double lat = Double.parseDouble(s.q("lat"));
      double lon = Double.parseDouble(s.q("lon"));
      return cities.stream()
          .min(java.util.Comparator.comparingDouble(c -> Math.hypot(c.lat() - lat, c.lon() - lon)))
          .orElse(null);
    }
    return null;
  }

  static double temperature(Seen s, double celsius) {
    String u = s.q("units");
    if ("imperial".equals(u)) {
      return Math.round((celsius * 9 / 5 + 32) * 100) / 100.0;
    }
    if ("metric".equals(u)) {
      return celsius;
    }
    return Math.round((celsius + 273.15) * 100) / 100.0;
  }

  static String description(Seen s, String english) {
    return "de".equals(s.q("lang")) ? "Leichter Regen" : english;
  }

  private static ObjectNode condition(Seen s) {
    ObjectNode w = F.objectNode();
    w.put("id", 500).put("main", "Rain").put("description", description(s, "light rain")).put("icon", "10d");
    return w;
  }

  Answer weather(Seen s) {
    if (!keyOk(s)) {
      return wrongKey();
    }
    City c = find(s);
    if (c == null) {
      return s.q("q") == null && s.q("id") == null
          ? error(400, "400", "wrong latitude")
          : cityNotFound();
    }
    ObjectNode o = F.objectNode();
    o.putObject("coord").put("lon", c.lon()).put("lat", c.lat());
    o.putArray("weather").add(condition(s));
    o.put("base", "stations");
    ObjectNode m = o.putObject("main");
    m.put("temp", temperature(s, 11.2)).put("feels_like", temperature(s, 10.4));
    m.put("temp_min", temperature(s, 9.8)).put("temp_max", temperature(s, 12.1));
    m.put("pressure", 1012).put("humidity", 81).put("sea_level", 1012).put("grnd_level", 1008);
    o.put("visibility", 10000);
    o.putObject("wind").put("speed", 4.1).put("deg", 250).put("gust", 7.2);
    o.putObject("rain").put("1h", 0.42);
    o.putObject("clouds").put("all", 75);
    o.put("dt", NOW);
    o.putObject("sys")
        .put("type", 2)
        .put("id", 2075535)
        .put("country", c.country())
        .put("sunrise", NOW - 20000)
        .put("sunset", NOW + 12000);
    o.put("timezone", c.utcOffset()).put("id", c.id()).put("name", c.name()).put("cod", 200);
    return Answer.json(o.toString());
  }

  Answer forecast(Seen s) {
    if (!keyOk(s)) {
      return wrongKey();
    }
    City c = find(s);
    if (c == null) {
      return cityNotFound();
    }
    int cnt = s.q("cnt") == null ? 40 : Math.min(40, Integer.parseInt(s.q("cnt")));
    ObjectNode o = F.objectNode();
    o.put("cod", "200").put("message", 0).put("cnt", cnt);
    ArrayNode list = o.putArray("list");
    for (int i = 0; i < cnt; i++) {
      long dt = NOW + 10800L * (i + 1);
      ObjectNode e = list.addObject();
      e.put("dt", dt);
      ObjectNode m = e.putObject("main");
      m.put("temp", temperature(s, 10.0 + i)).put("feels_like", temperature(s, 9.0 + i));
      m.put("temp_min", temperature(s, 9.5 + i)).put("temp_max", temperature(s, 10.5 + i));
      m.put("pressure", 1010).put("humidity", 70);
      e.putArray("weather").add(condition(s));
      e.putObject("clouds").put("all", 40);
      e.putObject("wind").put("speed", 3.5).put("deg", 200).put("gust", 6.0);
      e.put("visibility", 10000).put("pop", 0.25);
      if (i % 2 == 0) {
        e.putObject("rain").put("3h", 0.5);
      }
      e.putObject("sys").put("pod", "d");
      e.put("dt_txt", "2025-12-06 00:00:00");
    }
    ObjectNode city = o.putObject("city");
    city.put("id", c.id()).put("name", c.name());
    city.putObject("coord").put("lat", c.lat()).put("lon", c.lon());
    city.put("country", c.country()).put("population", 1000000).put("timezone", c.utcOffset());
    city.put("sunrise", NOW - 20000).put("sunset", NOW + 12000);
    return Answer.json(o.toString());
  }

  Answer oneCall(Seen s) {
    if (!keyOk(s)) {
      return wrongKey();
    }
    if (!oneCall.get()) {
      return noOneCall();
    }
    if (s.q("lat") == null || s.q("lon") == null) {
      return error(400, "400", "Nothing to geocode");
    }
    List<String> exclude = s.q("exclude") == null ? List.of() : List.of(s.q("exclude").split(","));
    City c = find(s);
    ObjectNode o = F.objectNode();
    o.put("lat", Double.parseDouble(s.q("lat"))).put("lon", Double.parseDouble(s.q("lon")));
    o.put("timezone", c.utcOffset() == 0 ? "Europe/London" : "Europe/Paris");
    o.put("timezone_offset", c.utcOffset());
    if (!exclude.contains("current")) {
      ObjectNode cur = o.putObject("current");
      cur.put("dt", NOW).put("sunrise", NOW - 20000).put("sunset", NOW + 12000);
      cur.put("temp", temperature(s, 11.2)).put("feels_like", temperature(s, 10.4));
      cur.put("pressure", 1012).put("humidity", 81).put("dew_point", temperature(s, 8.1));
      cur.put("uvi", 0.3).put("clouds", 75).put("visibility", 10000);
      cur.put("wind_speed", 4.1).put("wind_deg", 250).put("wind_gust", 7.2);
      cur.putArray("weather").add(condition(s));
      cur.putObject("rain").put("1h", 0.42);
    }
    if (!exclude.contains("minutely")) {
      o.putArray("minutely").addObject().put("dt", NOW).put("precipitation", 0);
    }
    if (!exclude.contains("hourly")) {
      ArrayNode h = o.putArray("hourly");
      for (int i = 0; i < 48; i++) {
        ObjectNode e = h.addObject();
        e.put("dt", NOW + 3600L * (i + 1));
        e.put("temp", temperature(s, 10.0 + i / 4.0)).put("feels_like", temperature(s, 9.0 + i / 4.0));
        e.put("pressure", 1011).put("humidity", 72).put("dew_point", temperature(s, 6.0));
        e.put("uvi", 0).put("clouds", 50).put("visibility", 10000);
        e.put("wind_speed", 3.0).put("wind_deg", 210).put("wind_gust", 5.5);
        e.putArray("weather").add(condition(s));
        e.put("pop", 0.3);
        if (i % 3 == 0) {
          e.putObject("rain").put("1h", 0.2);
        }
      }
    }
    if (!exclude.contains("daily")) {
      ArrayNode d = o.putArray("daily");
      for (int i = 0; i < 8; i++) {
        ObjectNode e = d.addObject();
        e.put("dt", NOW + 86400L * i).put("sunrise", NOW + 86400L * i - 20000).put("sunset", NOW + 86400L * i + 12000);
        e.put("moonrise", NOW + 86400L * i + 100).put("moonset", NOW + 86400L * i + 200).put("moon_phase", 0.25);
        e.put("summary", "Expect a day of partly cloudy with rain");
        ObjectNode t = e.putObject("temp");
        t.put("day", temperature(s, 12.0)).put("min", temperature(s, 7.0)).put("max", temperature(s, 13.0));
        t.put("night", temperature(s, 8.0)).put("eve", temperature(s, 10.0)).put("morn", temperature(s, 7.5));
        ObjectNode f = e.putObject("feels_like");
        f.put("day", temperature(s, 11.0)).put("night", temperature(s, 7.0));
        f.put("eve", temperature(s, 9.0)).put("morn", temperature(s, 6.5));
        e.put("pressure", 1013).put("humidity", 75).put("dew_point", temperature(s, 6.0));
        e.put("wind_speed", 5.0).put("wind_deg", 230).put("wind_gust", 9.0);
        e.putArray("weather").add(condition(s));
        e.put("clouds", 60).put("pop", 0.6).put("rain", 1.5).put("uvi", 1.2);
      }
    }
    if (!exclude.contains("alerts")) {
      ObjectNode a = o.putArray("alerts").addObject();
      a.put("sender_name", "Met Office").put("event", "Yellow wind warning");
      a.put("start", NOW + 3600).put("end", NOW + 36000).put("description", "Gusts up to 60 mph");
      a.putArray("tags").add("Wind");
    }
    return Answer.json(o.toString());
  }

  Answer geo(Seen s) {
    if (!keyOk(s)) {
      return wrongKey();
    }
    City c = find(s);
    ArrayNode a = F.arrayNode();
    if (c != null) {
      ObjectNode o = a.addObject();
      o.put("name", c.name());
      o.putObject("local_names").put("en", c.name());
      o.put("lat", c.lat()).put("lon", c.lon()).put("country", c.country());
      if (c == LONDON) {
        o.put("state", "England");
      }
    }
    return Answer.json(a.toString());
  }

  // ---------------------------------------------------------------- reading what was asked

  List<Seen> calls(String path) {
    return fake.seen("GET", path);
  }

  int count() {
    return fake.seen().size();
  }

  static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  @Override
  public void close() {
    fake.close();
  }

  // ---------------------------------------------------------------- harness

  /** A harness for the weather node with the account service "owm". */
  NodeHarness.Builder node(Map<String, ?> config) {
    Map<String, Object> c = new HashMap<>(config);
    c.putIfAbsent("account", "owm");
    return NodeHarness.of(Weather.class).config(c).service("owm", account());
  }
}
