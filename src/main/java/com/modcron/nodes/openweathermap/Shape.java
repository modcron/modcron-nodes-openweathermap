// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import java.time.Instant;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * OpenWeatherMap's answers (the current weather and 5 day / 3 hour forecast of the free
 * endpoints, and One Call 3.0) put in one shape, so a flow reads the same fields whichever the
 * key allowed. Fields OpenWeatherMap did not give are left out; rain and snow are 0 when it
 * gave none.
 */
final class Shape {
  private Shape() {}

  /** The units' words. */
  static ObjectNode units(String system) {
    ObjectNode u = Support.F.objectNode();
    u.put("system", system);
    u.put("temperature", system.equals("imperial") ? "°F" : system.equals("standard") ? "K" : "°C");
    u.put("windSpeed", system.equals("imperial") ? "mi/h" : "m/s");
    u.put("pressure", "hPa");
    u.put("rainAndSnow", "mm");
    u.put("visibility", "m");
    return u;
  }

  /** An instant from OpenWeatherMap's seconds since 1970, as ISO text. */
  static String time(JsonNode seconds) {
    return Instant.ofEpochSecond(seconds.asLong()).toString();
  }

  private static void copy(ObjectNode to, String as, JsonNode from) {
    if (from != null && !from.isMissingNode() && !from.isNull()) {
      to.set(as, from);
    }
  }

  private static void copyTime(ObjectNode to, String as, JsonNode from) {
    if (from != null && from.isNumber()) {
      to.put(as, time(from));
    }
  }

  private static void condition(ObjectNode to, JsonNode weather) {
    JsonNode w = weather.isArray() && !weather.isEmpty() ? weather.get(0) : null;
    if (w != null) {
      ObjectNode c = to.putObject("condition");
      copy(c, "id", w.path("id"));
      copy(c, "main", w.path("main"));
      copy(c, "description", w.path("description"));
      copy(c, "icon", w.path("icon"));
    }
  }

  /** How much fell: rain or snow as a number (a day), or {"1h": x} / {"3h": x}. */
  private static double amount(JsonNode n) {
    if (n.isNumber()) {
      return n.asDouble();
    }
    if (n.isObject()) {
      for (String k : new String[] {"1h", "3h"}) {
        if (n.path(k).isNumber()) {
          return n.path(k).asDouble();
        }
      }
    }
    return 0;
  }

  // ---------------------------------------------------------------- the free endpoints

  /** One moment of /data/2.5/weather or one entry of /data/2.5/forecast's list. */
  static ObjectNode freeItem(JsonNode n, boolean current) {
    ObjectNode o = Support.F.objectNode();
    copyTime(o, "time", n.path("dt"));
    JsonNode m = n.path("main");
    copy(o, "temperature", m.path("temp"));
    copy(o, "feelsLike", m.path("feels_like"));
    copy(o, "temperatureMin", m.path("temp_min"));
    copy(o, "temperatureMax", m.path("temp_max"));
    copy(o, "pressure", m.path("pressure"));
    copy(o, "humidity", m.path("humidity"));
    copy(o, "cloudiness", n.path("clouds").path("all"));
    copy(o, "visibility", n.path("visibility"));
    copy(o, "windSpeed", n.path("wind").path("speed"));
    copy(o, "windDirection", n.path("wind").path("deg"));
    copy(o, "windGust", n.path("wind").path("gust"));
    if (!current) {
      copy(o, "precipitationChance", n.path("pop"));
    }
    o.put("rain", amount(n.path("rain")));
    o.put("snow", amount(n.path("snow")));
    condition(o, n.path("weather"));
    if (current) {
      copyTime(o, "sunrise", n.path("sys").path("sunrise"));
      copyTime(o, "sunset", n.path("sys").path("sunset"));
    }
    return o;
  }

  /** The place of a /data/2.5/weather answer. */
  static ObjectNode freeCurrentPlace(JsonNode n) {
    ObjectNode p = Support.F.objectNode();
    copy(p, "id", n.path("id"));
    copy(p, "name", n.path("name"));
    copy(p, "country", n.path("sys").path("country"));
    copy(p, "latitude", n.path("coord").path("lat"));
    copy(p, "longitude", n.path("coord").path("lon"));
    copy(p, "utcOffsetSeconds", n.path("timezone"));
    return p;
  }

  /** The place of a /data/2.5/forecast answer. */
  static ObjectNode freeForecastPlace(JsonNode n) {
    JsonNode c = n.path("city");
    ObjectNode p = Support.F.objectNode();
    copy(p, "id", c.path("id"));
    copy(p, "name", c.path("name"));
    copy(p, "country", c.path("country"));
    copy(p, "latitude", c.path("coord").path("lat"));
    copy(p, "longitude", c.path("coord").path("lon"));
    copy(p, "utcOffsetSeconds", c.path("timezone"));
    return p;
  }

  static ArrayNode freeForecast(JsonNode n, int entries) {
    ArrayNode a = Support.F.arrayNode();
    for (JsonNode e : n.path("list")) {
      if (a.size() >= entries) {
        break;
      }
      a.add(freeItem(e, false));
    }
    return a;
  }

  // ---------------------------------------------------------------- One Call 3.0

  static ObjectNode oneCallItem(JsonNode n, boolean current) {
    ObjectNode o = Support.F.objectNode();
    copyTime(o, "time", n.path("dt"));
    copy(o, "temperature", n.path("temp"));
    copy(o, "feelsLike", n.path("feels_like"));
    copy(o, "pressure", n.path("pressure"));
    copy(o, "humidity", n.path("humidity"));
    copy(o, "dewPoint", n.path("dew_point"));
    copy(o, "uvIndex", n.path("uvi"));
    copy(o, "cloudiness", n.path("clouds"));
    copy(o, "visibility", n.path("visibility"));
    copy(o, "windSpeed", n.path("wind_speed"));
    copy(o, "windDirection", n.path("wind_deg"));
    copy(o, "windGust", n.path("wind_gust"));
    if (!current) {
      copy(o, "precipitationChance", n.path("pop"));
    }
    o.put("rain", amount(n.path("rain")));
    o.put("snow", amount(n.path("snow")));
    condition(o, n.path("weather"));
    if (current) {
      copyTime(o, "sunrise", n.path("sunrise"));
      copyTime(o, "sunset", n.path("sunset"));
    }
    return o;
  }

  static ObjectNode oneCallDay(JsonNode n) {
    ObjectNode o = Support.F.objectNode();
    copyTime(o, "time", n.path("dt"));
    copyTime(o, "sunrise", n.path("sunrise"));
    copyTime(o, "sunset", n.path("sunset"));
    copyTime(o, "moonrise", n.path("moonrise"));
    copyTime(o, "moonset", n.path("moonset"));
    copy(o, "moonPhase", n.path("moon_phase"));
    copy(o, "summary", n.path("summary"));
    JsonNode t = n.path("temp");
    if (t.isObject()) {
      ObjectNode to = o.putObject("temperature");
      copy(to, "morning", t.path("morn"));
      copy(to, "day", t.path("day"));
      copy(to, "evening", t.path("eve"));
      copy(to, "night", t.path("night"));
      copy(to, "min", t.path("min"));
      copy(to, "max", t.path("max"));
    }
    JsonNode f = n.path("feels_like");
    if (f.isObject()) {
      ObjectNode fo = o.putObject("feelsLike");
      copy(fo, "morning", f.path("morn"));
      copy(fo, "day", f.path("day"));
      copy(fo, "evening", f.path("eve"));
      copy(fo, "night", f.path("night"));
    }
    copy(o, "pressure", n.path("pressure"));
    copy(o, "humidity", n.path("humidity"));
    copy(o, "dewPoint", n.path("dew_point"));
    copy(o, "windSpeed", n.path("wind_speed"));
    copy(o, "windDirection", n.path("wind_deg"));
    copy(o, "windGust", n.path("wind_gust"));
    copy(o, "cloudiness", n.path("clouds"));
    copy(o, "precipitationChance", n.path("pop"));
    copy(o, "uvIndex", n.path("uvi"));
    o.put("rain", amount(n.path("rain")));
    o.put("snow", amount(n.path("snow")));
    condition(o, n.path("weather"));
    return o;
  }

  static ArrayNode alerts(JsonNode n) {
    ArrayNode a = Support.F.arrayNode();
    for (JsonNode e : n.path("alerts")) {
      ObjectNode o = a.addObject();
      copy(o, "sender", e.path("sender_name"));
      copy(o, "event", e.path("event"));
      copyTime(o, "start", e.path("start"));
      copyTime(o, "end", e.path("end"));
      copy(o, "description", e.path("description"));
      copy(o, "tags", e.path("tags"));
    }
    return a;
  }
}
