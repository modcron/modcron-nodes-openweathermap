// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Identical requests cost one call: the free plan allows 60 a minute. */
class CachingTest {
  FakeOwm owm;

  static final Map<String, Object> LONDON = Map.of("city", "London", "source", "free endpoints only");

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

  static JsonNode weather(Message m) {
    return m.payload().path("weather");
  }

  @Test
  void identicalRequestsAreOneCallAndSayHowOldTheAnswerIs() {
    try (NodeHarness h = owm.node(LONDON).start()) {
      h.send("{}");
      JsonNode first = weather(h.next("out"));
      h.advance(Duration.ofSeconds(30));
      h.send("{}");
      JsonNode second = weather(h.next("out"));
      assertThat(owm.calls("/data/2.5/weather")).hasSize(1);
      assertThat(first.path("cached").asBoolean()).isFalse();
      assertThat(second.path("cached").asBoolean()).isTrue();
      assertThat(second.path("fetchedAt").asString()).isEqualTo(first.path("fetchedAt").asString());
      assertThat(second.path("current")).isEqualTo(first.path("current"));
    }
  }

  @Test
  void anAnswerIsKeptOnlyForTheSecondsSet() {
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only", "cacheSeconds", 60)).start()) {
      h.send("{}");
      h.next("out");
      h.advance(Duration.ofSeconds(59));
      h.send("{}");
      h.next("out");
      assertThat(owm.calls("/data/2.5/weather")).hasSize(1);
      h.advance(Duration.ofSeconds(2));
      h.send("{}");
      JsonNode w = weather(h.next("out"));
      assertThat(owm.calls("/data/2.5/weather")).hasSize(2);
      assertThat(w.path("cached").asBoolean()).isFalse();
    }
  }

  @Test
  void zeroSecondsMeansNoCaching() {
    try (NodeHarness h = owm.node(Map.of("city", "London", "source", "free endpoints only", "cacheSeconds", 0)).start()) {
      h.send("{}");
      h.next("out");
      h.send("{}");
      h.next("out");
      assertThat(owm.calls("/data/2.5/weather")).hasSize(2);
      assertThat(Cache.SHARED.size()).isZero();
    }
  }

  @Test
  void otherUnitsLanguagesPlacesOrWhatIsAskedForAreOtherRequests() {
    try (NodeHarness a = owm.node(LONDON).start();
        NodeHarness b = owm.node(Map.of("city", "London", "source", "free endpoints only", "units", "imperial")).start();
        NodeHarness c = owm.node(Map.of("city", "London", "source", "free endpoints only", "language", "de")).start();
        NodeHarness d = owm.node(Map.of("city", "Paris", "source", "free endpoints only")).start();
        NodeHarness e =
            owm.node(Map.of("city", "London", "source", "free endpoints only", "show", "forecast")).start()) {
      for (NodeHarness h : List.of(a, b, c, d, e)) {
        h.send("{}");
        h.next("out");
      }
      assertThat(owm.calls("/data/2.5/weather")).hasSize(4);
      assertThat(owm.calls("/data/2.5/forecast")).hasSize(1);
      // and the same again is all from the cache
      for (NodeHarness h : List.of(a, b, c, d, e)) {
        h.send("{}");
        assertThat(weather(h.next("out")).path("cached").asBoolean()).isTrue();
      }
      assertThat(owm.count()).isEqualTo(5);
    }
  }

  @Test
  void nodesShareTheCacheButAnotherKeyNeverSeesAnswersOfThisOne() {
    try (NodeHarness a = owm.node(LONDON).start();
        NodeHarness b = owm.node(LONDON).start()) {
      a.send("{}");
      a.next("out");
      b.send("{}");
      assertThat(weather(b.next("out")).path("cached").asBoolean()).isTrue();
    }
    try (NodeHarness wrong =
        NodeHarness.of(Weather.class)
            .config(Map.of("account", "owm", "city", "London", "source", "free endpoints only"))
            .service("owm", new OpenWeatherMapAccount("ffffffffffffffffffffffffffffffff", owm.base()))
            .start()) {
      wrong.send("{}");
      assertThat(wrong.nextError().error().what()).startsWith("OpenWeatherMap answered 401");
    }
  }

  @Test
  void aFailureIsNeverKept() {
    AtomicInteger calls = new AtomicInteger();
    owm.fake.override(
        "GET",
        "/data/2.5/weather",
        s -> calls.getAndIncrement() == 0 ? FakeOwm.error(404, "404", "city not found") : owm.weather(s));
    try (NodeHarness h = owm.node(LONDON).start()) {
      h.send("{}");
      h.nextError();
      h.send("{}");
      assertThat(weather(h.next("out")).path("cached").asBoolean()).isFalse();
      assertThat(calls.get()).isEqualTo(2);
    }
  }

  @Test
  void identicalRequestsAtTheSameTimeWaitForTheOneCall() throws Exception {
    owm.fake.override(
        "GET",
        "/data/2.5/weather",
        s -> {
          try {
            Thread.sleep(500);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return owm.weather(s);
        });
    try (NodeHarness h = owm.node(LONDON).workers(6).start()) {
      for (int i = 0; i < 6; i++) {
        h.send("{\"n\":" + i + "}");
      }
      List<JsonNode> got = new ArrayList<>();
      for (int i = 0; i < 6; i++) {
        got.add(weather(h.next("out")));
      }
      assertThat(owm.calls("/data/2.5/weather")).hasSize(1);
      assertThat(got.stream().filter(w -> !w.path("cached").asBoolean()).count()).isEqualTo(1);
      assertThat(got).allSatisfy(w -> assertThat(w.path("current").path("temperature").asDouble()).isEqualTo(11.2));
    }
  }

  @Test
  void identicalRequestsAtTheSameTimeAllSeeTheFailureOfTheOneCall() {
    owm.fake.override(
        "GET",
        "/data/2.5/weather",
        s -> {
          try {
            Thread.sleep(300);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return FakeOwm.error(404, "404", "city not found");
        });
    try (NodeHarness h = owm.node(LONDON).workers(4).start()) {
      for (int i = 0; i < 4; i++) {
        h.send("{}");
      }
      for (int i = 0; i < 4; i++) {
        assertThat(h.nextError().error().what()).isEqualTo("OpenWeatherMap answered 404: city not found");
      }
      assertThat(owm.calls("/data/2.5/weather")).hasSize(1);
    }
  }

  @Test
  void aPlaceIsGeocodedOnceADayEvenWhenTheWeatherIsAskedAgainInOtherUnits() {
    try (NodeHarness a = owm.node(Map.of("city", "London", "units", "metric")).start();
        NodeHarness b = owm.node(Map.of("city", "London", "units", "imperial")).start()) {
      a.send("{}");
      a.next("out");
      b.send("{}");
      b.next("out");
      assertThat(owm.calls("/geo/1.0/direct")).hasSize(1);
      assertThat(owm.calls("/data/3.0/onecall")).hasSize(2);
      b.advance(Duration.ofHours(25));
      b.send("{}");
      b.next("out");
      assertThat(owm.calls("/geo/1.0/direct")).hasSize(2);
    }
  }

  // ---------------------------------------------------------------- the cache's bounds

  @Test
  void theCacheHoldsAtMostItsEntriesAndItsCharactersTheOldestGoFirst() throws Exception {
    Cache c = new Cache();
    java.time.Instant now = java.time.Instant.parse("2026-12-09T00:00:00Z");
    for (int i = 0; i < 1000; i++) {
      String json = "{\"n\":" + i + "}";
      c.get("k" + i, Duration.ofMinutes(5), now, true, () -> json);
    }
    assertThat(c.size()).isEqualTo(Cache.MAX_ENTRIES);
    assertThat(c.get("k999", Duration.ofMinutes(5), now, true, () -> "new").cached()).isTrue();
    assertThat(c.get("k0", Duration.ofMinutes(5), now, true, () -> "{}").cached()).isFalse();

    Cache big = new Cache();
    String chunk = "x".repeat(300_000);
    for (int i = 0; i < 20; i++) {
      big.get("b" + i, Duration.ofMinutes(5), now, true, () -> chunk);
    }
    assertThat(big.chars()).isLessThanOrEqualTo(Cache.MAX_CHARS);
    assertThat(big.size()).isEqualTo((int) (Cache.MAX_CHARS / chunk.length()));
    // the newest is there, the first is gone
    assertThat(big.get("b19", Duration.ofMinutes(5), now, true, () -> "n").cached()).isTrue();
    assertThat(big.get("b0", Duration.ofMinutes(5), now, true, () -> chunk).cached()).isFalse();

    Cache huge = new Cache();
    String over = "y".repeat(Cache.MAX_ENTRY_CHARS + 1);
    huge.get("h", Duration.ofMinutes(5), now, true, () -> over);
    assertThat(huge.size()).as("an answer over the largest is given but not kept").isZero();
  }

  @Test
  void anAnswerNewerThanTheClockIsNotTrustedBeyondASecond() throws Exception {
    Cache c = new Cache();
    java.time.Instant now = java.time.Instant.parse("2026-12-09T00:00:00Z");
    c.get("k", Duration.ofMinutes(5), now, true, () -> "{}");
    assertThat(c.get("k", Duration.ofMinutes(5), now.minusSeconds(3600), true, () -> "{}").cached()).isFalse();
  }

  @Test
  void aRequestWaitingForACallThatEndedWithAnErrorMakesItsOwnCall() throws Exception {
    Cache c = new Cache();
    java.time.Instant now = java.time.Instant.parse("2026-12-09T00:00:00Z");
    java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    AtomicInteger loads = new AtomicInteger();
    java.util.concurrent.atomic.AtomicReference<Throwable> first = new java.util.concurrent.atomic.AtomicReference<>();
    Thread one =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    c.get(
                        "k",
                        Duration.ofMinutes(5),
                        now,
                        true,
                        () -> {
                          loads.incrementAndGet();
                          started.countDown();
                          try {
                            release.await();
                          } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                          }
                          throw new AssertionError("cut short");
                        });
                  } catch (Throwable t) {
                    first.set(t);
                  }
                });
    started.await();
    java.util.concurrent.atomic.AtomicReference<Cache.Found> second = new java.util.concurrent.atomic.AtomicReference<>();
    Thread two =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    second.set(
                        c.get(
                            "k",
                            Duration.ofMinutes(5),
                            now,
                            true,
                            () -> {
                              loads.incrementAndGet();
                              return "{\"own\":true}";
                            }));
                  } catch (Exception e) {
                    throw new AssertionError(e);
                  }
                });
    Thread.sleep(300); // the second is now waiting for the first
    release.countDown();
    one.join(10_000);
    two.join(10_000);
    assertThat(first.get()).isInstanceOf(AssertionError.class).hasMessage("cut short");
    assertThat(second.get()).isNotNull();
    assertThat(second.get().json()).isEqualTo("{\"own\":true}");
    assertThat(loads.get()).isEqualTo(2);
  }
}
