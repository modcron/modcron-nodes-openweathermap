// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import com.modcron.kit.CallFailed;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * OpenWeatherMap: the current weather and the forecast of one place per Modcron message. Every call
 * is a read, so a lost connection is tried again; a 429 is waited out. Identical requests are
 * answered from a short cache, so a busy flow stays under the free plan's 60 calls a minute. Where
 * the key is allowed One Call 3.0 it is used; otherwise the free endpoints, in one result shape.
 */
@NodeType(
    id = "openweathermap",
    name = "OpenWeatherMap",
    category = "openweathermap",
    icon = "cloud",
    simulateSafe = true,
    description =
        "Asks OpenWeatherMap for the weather of one place for each Modcron message: the current"
            + " weather, the forecast, or both. The place is a city name (London, or London,GB), a"
            + " city id or coordinates, each from the Modcron message ({{payload.city}}) or fixed."
            + " Units (metric, imperial, standard) and the language of the descriptions are chosen"
            + " in the node. Where the API key is allowed One Call 3.0 it is used (hourly"
            + " forecast, daily forecast, alerts); otherwise the free endpoints (current weather"
            + " and the 3-hourly forecast of 5 days). The result has the same shape either way;"
            + " its source says which was used. OpenWeatherMap's free plan allows 60 calls a"
            + " minute, so identical requests are answered from a cache for a short time (2"
            + " minutes unless set; its fetchedAt and cached say how old an answer is). Anything"
            + " OpenWeatherMap refuses goes to the error output in its words, such as"
            + " 'OpenWeatherMap answered 404: city not found'. When simulated the weather is"
            + " asked for once (a real call, which counts against the key's quota), with no waiting"
            + " and nothing kept in the cache."
            + Help.NOT_TRIED)
public class Weather implements ProcessNode<Weather.Config> {

  /** Where the result goes when no result path is set. */
  static final String RESULT_PATH = "payload.weather";

  static final String BY_NAME = "city name";
  static final String BY_ID = "city id";
  static final String BY_COORDINATES = "coordinates";

  static final String CURRENT = "current";
  static final String FORECAST = "forecast";
  static final String BOTH = "current and forecast";

  static final String AUTOMATIC = "automatic";
  static final String ONE_CALL_ONLY = "One Call only";
  static final String FREE_ONLY = "free endpoints only";

  static final List<String> UNITS = List.of("metric", "imperial", "standard");

  /** The languages OpenWeatherMap describes the weather in (its own codes). */
  static final String[] LANGUAGES = {
    "af", "al", "ar", "az", "bg", "ca", "cz", "da", "de", "el", "en", "es", "eu", "fa", "fi", "fr",
    "gl", "he", "hi", "hr", "hu", "id", "it", "ja", "kr", "la", "lt", "mk", "nl", "no", "pl", "pt",
    "pt_br", "ro", "ru", "se", "sk", "sl", "sp", "sr", "sv", "th", "tr", "ua", "uk", "vi", "zh_cn",
    "zh_tw", "zu"
  };

  /** The most hourly entries One Call gives. */
  static final int ONE_CALL_HOURS = 48;

  /** The longest forecast the free endpoint gives, in hours (5 days). */
  static final int FREE_HOURS = 120;

  /** The most days One Call gives. */
  static final int MAX_DAYS = 8;

  /** The longest the cache may keep an answer, in seconds. */
  static final int MAX_CACHE_SECONDS = 3600;

  static final int DEFAULT_CACHE_SECONDS = 120;

  private static final Pattern NUMBER = Pattern.compile("-?[0-9]{1,3}(\\.[0-9]{1,10})?");

  public record Config(
      @Field(
              label = "Account",
              kind = FieldKind.SERVICE,
              serviceType = "openweathermap",
              required = true,
              help = Help.ACCOUNT)
          String account,
      @Field(
              label = "Place by",
              kind = FieldKind.SELECT,
              options = {BY_NAME, BY_ID, BY_COORDINATES},
              defaultValue = "\"" + BY_NAME + "\"",
              help =
                  "How the place is given. city name: its name, such as London, or London,GB with"
                      + " a country code (in the US: Springfield,IL,US). city id: OpenWeatherMap's"
                      + " number for a city (2643743 for London). coordinates: a latitude and a"
                      + " longitude.")
          String location,
      @Field(
              label = "City",
              templates = true,
              showWhen = "location=" + BY_NAME,
              help =
                  "The city's name, with a country code to be exact: London,GB. A flow that takes"
                      + " it from the Modcron message uses {{payload.city}}. May use {{path}}.")
          String city,
      @Field(
              label = "City id",
              templates = true,
              showWhen = "location=" + BY_ID,
              help =
                  "OpenWeatherMap's number for the city, such as 2643743. May use {{path}}.")
          String cityId,
      @Field(
              label = "Latitude",
              templates = true,
              showWhen = "location=" + BY_COORDINATES,
              help = "Degrees north (negative: south), from -90 to 90, such as 51.5072. May use {{path}}.")
          String latitude,
      @Field(
              label = "Longitude",
              templates = true,
              showWhen = "location=" + BY_COORDINATES,
              help = "Degrees east (negative: west), from -180 to 180, such as -0.1276. May use {{path}}.")
          String longitude,
      @Field(
              label = "Show",
              kind = FieldKind.SELECT,
              options = {CURRENT, FORECAST, BOTH},
              defaultValue = "\"" + CURRENT + "\"",
              help =
                  "What to ask for: the current weather, the forecast, or both. The result has"
                      + " current and forecast (and daily and alerts from One Call).")
          String show,
      @Field(
              label = "Units",
              kind = FieldKind.SELECT,
              options = {"metric", "imperial", "standard"},
              defaultValue = "\"metric\"",
              help =
                  "metric: °C and m/s. imperial: °F and mi/h. standard: kelvin and m/s. Pressure"
                      + " is always hPa, rain and snow mm, visibility metres. The result's units"
                      + " says which.")
          String units,
      @Field(
              label = "Language",
              kind = FieldKind.SELECT,
              options = {
                "af", "al", "ar", "az", "bg", "ca", "cz", "da", "de", "el", "en", "es", "eu",
                "fa", "fi", "fr", "gl", "he", "hi", "hr", "hu", "id", "it", "ja", "kr", "la",
                "lt", "mk", "nl", "no", "pl", "pt", "pt_br", "ro", "ru", "se", "sk", "sl", "sp",
                "sr", "sv", "th", "tr", "ua", "uk", "vi", "zh_cn", "zh_tw", "zu"
              },
              defaultValue = "\"en\"",
              help =
                  "The language of the weather's description (such as 'light rain'), by"
                      + " OpenWeatherMap's own codes: en, de, fr, es, it, ja, pt_br, zh_cn ...")
          String language,
      @Field(
              label = "Forecast hours",
              kind = FieldKind.NUMBER,
              defaultValue = "24",
              showWhen = "show=" + FORECAST + "|" + BOTH,
              help =
                  "How many hours ahead the forecast goes: 1 to 120. One Call gives an entry for"
                      + " every hour, up to 48; the free endpoints one for every 3 hours, up to"
                      + " 120 (5 days).")
          Integer forecastHours,
      @Field(
              label = "Daily days",
              kind = FieldKind.NUMBER,
              defaultValue = "0",
              showWhen = "show=" + FORECAST + "|" + BOTH,
              help =
                  "How many days of daily forecast (minimum and maximum, sunrise, summary ...):"
                      + " 0 for none, up to 8. Only One Call gives it: with the free endpoints the"
                      + " result has none, and its notes say so.")
          Integer dailyDays,
      @Field(
              label = "Source",
              kind = FieldKind.SELECT,
              options = {AUTOMATIC, ONE_CALL_ONLY, FREE_ONLY},
              defaultValue = "\"" + AUTOMATIC + "\"",
              help =
                  "Which OpenWeatherMap API to use. automatic: One Call 3.0 where the key is"
                      + " allowed it, else the free endpoints (a key One Call refuses is not asked"
                      + " there again for an hour). One Call only: an error if the key is refused."
                      + " free endpoints only: never One Call, so no daily forecast or alerts.")
          String source,
      @Field(
              label = "Cache seconds",
              kind = FieldKind.NUMBER,
              defaultValue = "120",
              help =
                  "How long an answer is kept for identical requests (the same key, place, units"
                      + " and language): 0 to 3600 seconds, 0 for never. OpenWeatherMap updates"
                      + " the weather about every 10 minutes, and its free plan allows 60 calls"
                      + " a minute. All the OpenWeatherMap nodes share the cache, which is small:"
                      + " the oldest answers go first.")
          Integer cacheSeconds,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + RESULT_PATH + "\"",
              help =
                  "Where the weather is written. Must be under payload. The Modcron message's"
                      + " other fields are kept.")
          String resultPath) {}

  private volatile Api.Holder holder;

  @Override
  public void start(NodeHost<Config> host) {
    holder = new Api.Holder(host.config().account());
  }

  @Override
  public void stop(NodeHost<Config> host) {
    Api.Holder h = holder;
    if (h != null) {
      h.close();
    }
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    Request r = Request.of(c, in);
    Api.Holder h = holder;
    ObjectNode result;
    try (Api.Use use = h.take(host)) {
      result = new Run(use.api(), r, host.now(), host).run();
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), result));
  }

  // ---------------------------------------------------------------- the request

  /** The place, as the node's fields and the Modcron message give it. */
  record Place(String kind, String name, String id, String lat, String lon) {
    /** The parameters that name the place at the free endpoints. */
    Map<String, String> query() {
      Map<String, String> q = new LinkedHashMap<>();
      switch (kind) {
        case BY_ID -> q.put("id", id);
        case BY_COORDINATES -> {
          q.put("lat", lat);
          q.put("lon", lon);
        }
        default -> q.put("q", name);
      }
      return q;
    }
  }

  /** What one Modcron message asks for, checked. */
  record Request(
      Place place,
      boolean current,
      boolean forecast,
      String units,
      String language,
      int hours,
      int days,
      String source,
      Duration ttl) {

    static Request of(Config c, Message in) throws NodeError {
      String kind = Support.blank(c.location()) ? BY_NAME : c.location();
      Place place =
          switch (kind) {
            case BY_NAME -> {
              String name = Support.required(c.city(), in, "city");
              if (name.length() > 120 || name.codePoints().anyMatch(Character::isISOControl)) {
                throw new NodeError(
                    "The city must be a name such as London or London,GB, not '"
                        + Support.cut(name.replaceAll("\\p{Cntrl}", " "), 40)
                        + "'");
              }
              yield new Place(kind, name, null, null, null);
            }
            case BY_ID -> {
              String id = Support.required(c.cityId(), in, "city id");
              if (!id.matches("[0-9]{1,12}")) {
                throw new NodeError(
                    "The city id must be a whole number such as 2643743, not '"
                        + Support.cut(id, 40)
                        + "'");
              }
              yield new Place(kind, null, id, null, null);
            }
            case BY_COORDINATES -> {
              String lat = coordinate(Support.required(c.latitude(), in, "latitude"), "latitude", 90);
              String lon =
                  coordinate(Support.required(c.longitude(), in, "longitude"), "longitude", 180);
              yield new Place(kind, null, null, lat, lon);
            }
            default ->
                throw new NodeError(
                    "Place by must be one of " + String.join(", ", BY_NAME, BY_ID, BY_COORDINATES));
          };
      String show = Support.blank(c.show()) ? CURRENT : c.show();
      if (!List.of(CURRENT, FORECAST, BOTH).contains(show)) {
        throw new NodeError("Show must be one of " + String.join(", ", CURRENT, FORECAST, BOTH));
      }
      String units = Support.blank(c.units()) ? "metric" : c.units();
      if (!UNITS.contains(units)) {
        throw new NodeError("Units must be one of " + String.join(", ", UNITS));
      }
      String language = Support.blank(c.language()) ? "en" : c.language().strip();
      if (!List.of(LANGUAGES).contains(language)) {
        throw new NodeError(
            "OpenWeatherMap has no language '"
                + Support.cut(language, 20)
                + "': use one of its codes, such as en, de, fr, es, it, pt_br or zh_cn");
      }
      String source = Support.blank(c.source()) ? AUTOMATIC : c.source();
      if (!List.of(AUTOMATIC, ONE_CALL_ONLY, FREE_ONLY).contains(source)) {
        throw new NodeError(
            "Source must be one of " + String.join(", ", AUTOMATIC, ONE_CALL_ONLY, FREE_ONLY));
      }
      boolean forecast = !show.equals(CURRENT);
      int hours = c.forecastHours() == null ? 24 : c.forecastHours();
      int days = c.dailyDays() == null ? 0 : c.dailyDays();
      if (forecast) {
        if (hours < 1 || hours > FREE_HOURS) {
          throw new NodeError("Forecast hours must be from 1 to " + FREE_HOURS);
        }
        if (days < 0 || days > MAX_DAYS) {
          throw new NodeError("Daily days must be from 0 to " + MAX_DAYS);
        }
        if (source.equals(ONE_CALL_ONLY) && hours > ONE_CALL_HOURS) {
          throw new NodeError(
              "One Call gives at most " + ONE_CALL_HOURS + " hours of hourly forecast, not " + hours);
        }
        if (source.equals(FREE_ONLY) && days > 0) {
          throw new NodeError(
              "The free endpoints have no daily forecast: set Daily days to 0, or use One Call");
        }
      }
      int cache = c.cacheSeconds() == null ? DEFAULT_CACHE_SECONDS : c.cacheSeconds();
      if (cache < 0 || cache > MAX_CACHE_SECONDS) {
        throw new NodeError("Cache seconds must be from 0 to " + MAX_CACHE_SECONDS);
      }
      return new Request(
          place,
          !show.equals(FORECAST),
          forecast,
          units,
          language,
          hours,
          forecast ? days : 0,
          source,
          Duration.ofSeconds(cache));
    }

    private static String coordinate(String text, String what, int max) throws NodeError {
      if (!NUMBER.matcher(text).matches() || Math.abs(Double.parseDouble(text)) > max) {
        throw new NodeError(
            "The " + what + " must be a number from -" + max + " to " + max + ", not '"
                + Support.cut(text, 40) + "'");
      }
      return text;
    }
  }

  // ---------------------------------------------------------------- one run

  /** One request made: One Call where allowed, else the free endpoints. */
  private static final class Run {
    final Api api;
    final Request r;
    final Instant now;
    final NodeHost<Config> host;
    final List<String> notes = new ArrayList<>();
    Instant oldest;
    boolean allCached = true;

    Run(Api api, Request r, Instant now, NodeHost<Config> host) {
      this.api = api;
      this.r = r;
      this.now = now;
      this.host = host;
    }

    ObjectNode run() throws NodeError {
      boolean tryOneCall =
          !r.source().equals(FREE_ONLY)
              && !(r.source().equals(AUTOMATIC) && api.oneCallRefused(now));
      ObjectNode result = null;
      if (tryOneCall) {
        result = oneCall();
      } else if (r.source().equals(AUTOMATIC) && (r.days() > 0)) {
        notes.add(
            "No daily forecast: One Call 3.0 refused this key lately, and the free endpoints have"
                + " none");
      }
      if (result == null) {
        result = free();
      }
      result.set("units", Shape.units(r.units()));
      result.put("fetchedAt", (oldest == null ? now : oldest).toString());
      result.put("cached", allCached);
      if (api.simulating()) {
        result.put("simulated", true);
        host.log().info("Simulated: asked OpenWeatherMap once for the weather; nothing was kept");
      }
      ArrayNode n = result.putArray("notes");
      notes.forEach(n::add);
      return result;
    }

    private Duration placeTtl() {
      return r.ttl().isZero() ? Duration.ZERO : Api.PLACE_KEPT;
    }

    private Map<String, String> common() {
      Map<String, String> q = new LinkedHashMap<>();
      q.put("units", r.units());
      q.put("lang", r.language());
      return q;
    }

    private JsonNode got(String path, Map<String, String> q, Duration ttl) throws NodeError {
      Api.Got g = api.get(path, q, ttl, now);
      if (oldest == null || g.at().isBefore(oldest)) {
        oldest = g.at();
      }
      allCached &= g.cached();
      return g.json();
    }

    // -------------------------------------------------------------- One Call 3.0

    /** The result from One Call, or null when the key is refused there and the free endpoints may be used. */
    private ObjectNode oneCall() throws NodeError {
      ObjectNode place = Support.F.objectNode();
      String lat;
      String lon;
      switch (r.place().kind()) {
        case BY_COORDINATES -> {
          lat = r.place().lat();
          lon = r.place().lon();
          place.put("latitude", Double.parseDouble(lat));
          place.put("longitude", Double.parseDouble(lon));
        }
        case BY_ID -> {
          Map<String, String> q = new LinkedHashMap<>(r.place().query());
          q.putAll(common());
          JsonNode w = got("/data/2.5/weather", q, placeTtl());
          place = Shape.freeCurrentPlace(w);
          lat = place.path("latitude").asString();
          lon = place.path("longitude").asString();
        }
        default -> {
          JsonNode found =
              got(
                  "/geo/1.0/direct",
                  Map.of("q", r.place().name(), "limit", "1"),
                  placeTtl());
          JsonNode first = found.isArray() && !found.isEmpty() ? found.get(0) : null;
          if (first == null || !first.path("lat").isNumber() || !first.path("lon").isNumber()) {
            throw new NodeError(
                api.scrub(
                    "OpenWeatherMap knows no place called '"
                        + Support.cut(r.place().name(), 60)
                        + "' (try London,GB: the city and a country code)"));
          }
          place.put("name", first.path("name").asString(r.place().name()));
          if (first.has("country")) {
            place.put("country", first.path("country").asString());
          }
          if (first.has("state")) {
            place.put("state", first.path("state").asString());
          }
          place.set("latitude", first.path("lat"));
          place.set("longitude", first.path("lon"));
          lat = first.path("lat").asString();
          lon = first.path("lon").asString();
        }
      }
      List<String> exclude = new ArrayList<>(List.of("minutely"));
      if (!r.current()) {
        exclude.add("current");
      }
      if (!r.forecast()) {
        exclude.add("hourly");
      }
      if (!r.forecast() || r.days() == 0) {
        exclude.add("daily");
      }
      Map<String, String> q = new LinkedHashMap<>();
      q.put("lat", lat);
      q.put("lon", lon);
      q.put("exclude", String.join(",", exclude));
      q.putAll(common());
      JsonNode body;
      try {
        body = got("/data/3.0/onecall", q, r.ttl());
      } catch (CallFailed f) {
        if (!Api.keyRefused(f)) {
          throw f;
        }
        if (r.source().equals(ONE_CALL_ONLY)) {
          throw new NodeError(
              f.getMessage()
                  + ". One Call 3.0 needs its own subscription ('One Call by Call'); choose Source"
                  + " automatic or free endpoints only to use the free endpoints",
              f);
        }
        api.noteOneCallRefused(now);
        host.log()
            .info(
                "OpenWeatherMap refused One Call 3.0 for this key; the free endpoints are used,"
                    + " and One Call is not asked again for an hour");
        notes.add(
            "One Call 3.0 refused this key (OpenWeatherMap answered 401), so the free endpoints"
                + " were used"
                + (r.days() > 0 ? " and there is no daily forecast" : ""));
        return null;
      }
      ObjectNode out = Support.F.objectNode();
      out.put("source", "one-call");
      if (body.has("timezone")) {
        place.put("timezone", body.path("timezone").asString());
      }
      if (body.has("timezone_offset")) {
        place.set("utcOffsetSeconds", body.path("timezone_offset"));
      }
      out.set("location", place);
      if (r.current()) {
        out.set("current", Shape.oneCallItem(body.path("current"), true));
      }
      if (r.forecast()) {
        ArrayNode hourly = Support.F.arrayNode();
        int want = Math.min(r.hours(), ONE_CALL_HOURS);
        for (JsonNode h : body.path("hourly")) {
          if (hourly.size() >= want) {
            break;
          }
          hourly.add(Shape.oneCallItem(h, false));
        }
        if (r.hours() > ONE_CALL_HOURS) {
          notes.add(
              "One Call gives "
                  + ONE_CALL_HOURS
                  + " hours of hourly forecast; "
                  + r.hours()
                  + " were asked for");
        }
        out.set("forecast", hourly);
        out.put("forecastStepHours", 1);
        if (r.days() > 0) {
          ArrayNode daily = Support.F.arrayNode();
          for (JsonNode d : body.path("daily")) {
            if (daily.size() >= r.days()) {
              break;
            }
            daily.add(Shape.oneCallDay(d));
          }
          out.set("daily", daily);
        }
      }
      out.set("alerts", Shape.alerts(body));
      return out;
    }

    // -------------------------------------------------------------- the free endpoints

    private ObjectNode free() throws NodeError {
      ObjectNode out = Support.F.objectNode();
      out.put("source", "free");
      ObjectNode place = null;
      if (r.current()) {
        Map<String, String> q = new LinkedHashMap<>(r.place().query());
        q.putAll(common());
        JsonNode w = got("/data/2.5/weather", q, r.ttl());
        place = Shape.freeCurrentPlace(w);
        out.set("location", place);
        out.set("current", Shape.freeItem(w, true));
      }
      if (r.forecast()) {
        int entries = Math.min(40, (r.hours() + 2) / 3);
        Map<String, String> q = new LinkedHashMap<>(r.place().query());
        q.putAll(common());
        q.put("cnt", Integer.toString(entries));
        JsonNode f = got("/data/2.5/forecast", q, r.ttl());
        if (place == null) {
          out.set("location", Shape.freeForecastPlace(f));
        }
        out.set("forecast", Shape.freeForecast(f, entries));
        out.put("forecastStepHours", 3);
        if (r.days() > 0 && notes.stream().noneMatch(s -> s.contains("daily"))) {
          notes.add("No daily forecast: the free endpoints have none (it needs One Call 3.0)");
        }
      }
      return out;
    }
  }

  // ---------------------------------------------------------------- validation

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    String kind = Support.blank(c.location()) ? BY_NAME : c.location();
    switch (kind) {
      case BY_NAME -> {
        if (Support.blank(c.city())) {
          problems.add(Problem.error("city", "Give the city: a name, or a {{path}}."));
        }
      }
      case BY_ID -> {
        if (Support.blank(c.cityId())) {
          problems.add(Problem.error("cityId", "Give the city id: a number, or a {{path}}."));
        } else if (!c.cityId().contains("{{") && !c.cityId().strip().matches("[0-9]{1,12}")) {
          problems.add(Problem.error("cityId", "A city id is a whole number, such as 2643743."));
        }
      }
      case BY_COORDINATES -> {
        coordinateProblem("latitude", c.latitude(), 90, problems);
        coordinateProblem("longitude", c.longitude(), 180, problems);
      }
      default ->
          problems.add(
              Problem.error(
                  "location", "Choose one of " + String.join(", ", BY_NAME, BY_ID, BY_COORDINATES)));
    }
    Support.checkTemplate("city", c.city(), problems);
    Support.checkTemplate("cityId", c.cityId(), problems);
    Support.checkTemplate("latitude", c.latitude(), problems);
    Support.checkTemplate("longitude", c.longitude(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    String show = Support.blank(c.show()) ? CURRENT : c.show();
    if (!List.of(CURRENT, FORECAST, BOTH).contains(show)) {
      problems.add(Problem.error("show", "Choose one of " + String.join(", ", CURRENT, FORECAST, BOTH)));
    }
    if (c.units() != null && !UNITS.contains(c.units())) {
      problems.add(Problem.error("units", "Choose one of " + String.join(", ", UNITS)));
    }
    if (!Support.blank(c.language()) && !List.of(LANGUAGES).contains(c.language().strip())) {
      problems.add(
          Problem.error("language", "OpenWeatherMap has no such language code: choose one from the list."));
    }
    String source = Support.blank(c.source()) ? AUTOMATIC : c.source();
    if (!List.of(AUTOMATIC, ONE_CALL_ONLY, FREE_ONLY).contains(source)) {
      problems.add(
          Problem.error("source", "Choose one of " + String.join(", ", AUTOMATIC, ONE_CALL_ONLY, FREE_ONLY)));
    }
    if (!show.equals(CURRENT)) {
      Integer h = c.forecastHours();
      if (h != null && (h < 1 || h > FREE_HOURS)) {
        problems.add(Problem.error("forecastHours", "From 1 to " + FREE_HOURS + " hours."));
      } else if (h != null && h > ONE_CALL_HOURS && source.equals(ONE_CALL_ONLY)) {
        problems.add(
            Problem.error(
                "forecastHours", "One Call gives at most " + ONE_CALL_HOURS + " hours of hourly forecast."));
      }
      Integer d = c.dailyDays();
      if (d != null && (d < 0 || d > MAX_DAYS)) {
        problems.add(Problem.error("dailyDays", "From 0 to " + MAX_DAYS + " days."));
      } else if (d != null && d > 0 && source.equals(FREE_ONLY)) {
        problems.add(
            Problem.error(
                "dailyDays", "The free endpoints have no daily forecast: use 0, or let One Call be used."));
      }
    }
    Integer s = c.cacheSeconds();
    if (s != null && (s < 0 || s > MAX_CACHE_SECONDS)) {
      problems.add(Problem.error("cacheSeconds", "From 0 to " + MAX_CACHE_SECONDS + " seconds."));
    }
    return problems;
  }

  private static void coordinateProblem(String field, String v, int max, List<Problem> problems) {
    if (Support.blank(v)) {
      problems.add(Problem.error(field, "Give the " + field + ": a number, or a {{path}}."));
    } else if (!v.contains("{{")) {
      String t = v.strip();
      if (!NUMBER.matcher(t).matches() || Math.abs(Double.parseDouble(t)) > max) {
        problems.add(Problem.error(field, "A number from -" + max + " to " + max + "."));
      }
    }
  }
}
