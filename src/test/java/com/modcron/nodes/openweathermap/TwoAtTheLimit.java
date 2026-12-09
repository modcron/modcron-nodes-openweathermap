// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import com.modcron.kit.testing.FakeService;
import com.modcron.kit.testing.FakeService.Answer;
import com.modcron.kit.testing.SmallServer;
import com.modcron.node.Field;
import com.modcron.node.Message;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.node.ObjectNode;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: in a real engine with working memory sized as a server sizes it ({@link SmallServer}),
 * two at once: a burst of 1,000 requests for 1,000 different places (each answer is kept in the
 * cache until it is full, then the oldest go), and requests whose answers are just under and over
 * the largest answer the node reads. Each must end in a result or a refusal in words, never an
 * exit. Prints what arrived; exits 0 when all 1,000 got their weather, the large answer was read
 * and the one over the cap was refused in words; 1 otherwise.
 */
public final class TwoAtTheLimit {
  static final int PLACES = 1_000;

  private TwoAtTheLimit() {}

  /** Sends one Modcron message per place, as fast as the flow takes them. */
  @NodeType(id = "owm-limit-burst", name = "Burst", category = "triggers")
  public static class Burst implements TriggerNode<Burst.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Thread.ofVirtual()
          .start(
              () -> {
                for (int i = 0; i < PLACES; i++) {
                  ObjectNode p = host.json().objectNode().put("city", "Place" + i);
                  while (true) {
                    try {
                      host.emit("out", host.newMessage(p));
                      break;
                    } catch (RuntimeException busy) {
                      try {
                        Thread.sleep(20);
                      } catch (InterruptedException e) {
                        return;
                      }
                    }
                  }
                }
              });
    }
  }

  /** Sends the two requests with the largest answers. */
  @NodeType(id = "owm-limit-large", name = "Large", category = "triggers")
  public static class Large implements TriggerNode<Large.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Thread.ofVirtual()
          .start(
              () -> {
                for (String city : List.of("Large", "TooLarge")) {
                  host.emit("out", host.newMessage(host.json().objectNode().put("city", city)));
                }
              });
    }
  }

  /** Puts an error's words in the payload, for the sink, which keeps payloads only. */
  @NodeType(id = "owm-limit-words", name = "Words", category = "general")
  public static class Words implements ProcessNode<Words.Config> {
    public record Config(@Field String note) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      String what = in.error() == null ? "(no error)" : in.error().what();
      return Outputs.to("out", in.withPayload(host.json().objectNode().put("refused", what)));
    }
  }

  static Answer weather(FakeService.Seen s) {
    String q = s.q("q");
    if ("Large".equals(q)) {
      // just under the answer cap
      return Answer.generated(
          "{\"cod\":200,\"id\":1,\"name\":\"Large\",\"pad\":\"", Api.ANSWER_CAP - 1000, "\"}");
    }
    if ("TooLarge".equals(q)) {
      return Answer.generated("{\"cod\":200,\"id\":2,\"name\":\"TooLarge\",\"pad\":\"", 4L << 20, "\"}");
    }
    ObjectNode o = FakeOwm.F.objectNode();
    o.putObject("coord").put("lon", 1.0).put("lat", 2.0);
    o.putArray("weather").addObject().put("id", 500).put("main", "Rain").put("description", "light rain");
    o.putObject("main").put("temp", 11.2).put("humidity", 80);
    o.put("dt", 1_765_000_000L).put("id", 3).put("name", q).put("cod", 200);
    return Answer.json(o.toString());
  }

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok;
    try (FakeService fake = FakeService.start()) {
      fake.on("GET", "/data/2.5/weather", TwoAtTheLimit::weather);
      try (SmallServer server =
          SmallServer.start(
              Weather.class,
              OpenWeatherMapAccount.class,
              Burst.class,
              Large.class,
              Words.class)) {
        System.out.println("Working memory: " + (server.workBytes() >> 20) + " MiB");
        server.service("owm", new OpenWeatherMapAccount(FakeOwm.KEY, fake.base()));
        Map<String, Object> cfg =
            Map.of("account", "owm", "city", "{{payload.city}}", "source", "free endpoints only");
        server.node("burst", "owm-limit-burst", Map.of());
        server.node("large", "owm-limit-large", Map.of());
        server.node("w1", "openweathermap", cfg).toSink("w1", "out");
        server.node("w2", "openweathermap", cfg).toSink("w2", "out");
        server.node("words", "owm-limit-words", Map.of());
        server.wire("burst", "out", "w1");
        server.wire("large", "out", "w2");
        server.wire("w2", "error", "words").toSink("words", "out");
        server.deploy();
        server.awaitArrived(PLACES + 2, Duration.ofSeconds(180));
        long weather = 0;
        long large = 0;
        String refused = "nothing";
        for (SmallServer.Arrived a : server.arrived()) {
          if (a.payload().has("refused")) {
            refused = a.payload().path("refused").asString();
          } else if ("Large".equals(a.payload().path("weather").path("location").path("name").asString())) {
            large++;
          } else if (a.payload().has("weather")) {
            weather++;
          }
        }
        System.out.println("Weather for " + weather + " of " + PLACES + " places");
        System.out.println("The large answer: " + (large == 1 ? "read" : "NOT read"));
        System.out.println("The answer over the cap: " + refused);
        System.out.println("Cache: " + Cache.SHARED.size() + " answers, " + Cache.SHARED.chars() + " characters");
        ok =
            weather == PLACES
                && large == 1
                && refused.contains("larger")
                && Cache.SHARED.size() <= Cache.MAX_ENTRIES
                && Cache.SHARED.chars() <= Cache.MAX_CHARS;
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
