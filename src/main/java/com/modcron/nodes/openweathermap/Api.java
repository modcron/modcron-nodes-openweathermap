// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenWeatherMap's web API for one account, through the kit's {@link KitHttp}, so the house rules
 * hold: every call is a GET (safe to repeat, so tried again after a lost connection or a 502, 503
 * or 504), a 429 is waited out, answers are read under the node's working memory, errors are in
 * OpenWeatherMap's own words, and the API key is blanked in every text. Identical calls are
 * answered from the plugin's {@link Cache}.
 *
 * <p>OpenWeatherMap takes the key as the {@code appid} query parameter, so the key is given to
 * the client as a secret: the kit blanks it wherever it writes an address.
 */
final class Api implements AutoCloseable {
  /** The service's name in errors and log lines. */
  static final String SERVICE = "OpenWeatherMap";

  /** How long a key refused by One Call is not tried there again. */
  static final Duration ONE_CALL_REFUSAL_MEMORY = Duration.ofHours(1);

  /** How long a place's coordinates are kept: a place does not move. */
  static final Duration PLACE_KEPT = Duration.ofHours(24);

  /**
   * The largest answer read: the largest real answer (One Call with 48 hours, 8 days and alerts)
   * is under 100 KB, so a few MiB is room enough and keeps a stray answer small.
   */
  static final long ANSWER_CAP = 2L * 1024 * 1024;

  static final JsonMapper JSON = JsonMapper.builder().build();

  private static final ConcurrentHashMap<String, Instant> ONE_CALL_REFUSED =
      new ConcurrentHashMap<>();

  private final KitHttp http;
  private final OpenWeatherMapAccount settings; // what it was made from
  private final String key;
  private final String keyId; // a short fingerprint of the key, for cache keys: never the key
  private final String server;

  // How many messages are using this client now, and whether it has been replaced (or its node
  // stopped): it is closed when both are so, never under a call still using it.
  private int inUse; // guarded by this
  private boolean retired; // guarded by this
  private boolean closed; // guarded by this

  Api(KitHttp http, OpenWeatherMapAccount settings, String key) {
    this.http = http;
    this.settings = settings;
    this.key = key;
    this.keyId = fingerprint(key);
    this.server = settings.server();
  }

  /**
   * A client for the account's settings as they are now (the server fills in the secret fields at
   * each call, so a key changed in the server's encrypted secrets file is seen at once).
   *
   * @throws NodeError in words if there is no such service, no key, or an address that will not do
   */
  static Api of(NodeHost<?> host, String service) throws NodeError {
    return make(host, settings(host, service), service);
  }

  static OpenWeatherMapAccount settings(NodeHost<?> host, String service) throws NodeError {
    if (service == null || service.isBlank()) {
      throw new NodeError("Choose an OpenWeatherMap account service");
    }
    OpenWeatherMapAccount a = host.service(service, OpenWeatherMapAccount.class);
    if (a == null) {
      throw new NodeError("There is no OpenWeatherMap account service named '" + service + "'");
    }
    return a;
  }

  static Api make(NodeHost<?> host, OpenWeatherMapAccount a, String service) throws NodeError {
    String key = a.apiKey() == null ? "" : a.apiKey().strip();
    if (key.isEmpty()) {
      throw new NodeError("The OpenWeatherMap account service '" + service + "' has no API key");
    }
    if (key.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
      // never the key itself, nor a part of it
      throw new NodeError(
          "The API key of the OpenWeatherMap account service '"
              + service
              + "' has a space or a control character in it: copy it again from the API keys page"
              + " of your OpenWeatherMap account");
    }
    KitHttp.Builder kit;
    try {
      kit = KitHttp.of(host, a.server());
    } catch (IllegalArgumentException e) {
      throw new NodeError(
          "The API server of the OpenWeatherMap account service '"
              + service
              + "': "
              + e.getMessage());
    }
    kit.service(SERVICE).secret(key).answerCap(ANSWER_CAP).errorWords(Api::words);
    return new Api(kit.build(), a, key);
  }

  /** Whether this client was made from these settings. */
  boolean uses(OpenWeatherMapAccount now) {
    return settings.equals(now);
  }

  /** Whether the node is simulated: the client makes one try and never waits. */
  boolean simulating() {
    return http.simulating();
  }

  /** The text with the key blanked. */
  String scrub(String text) {
    return http.scrub(text);
  }

  // ---------------------------------------------------------------- One Call refusals

  /** Whether this key was refused by One Call lately (so it is not asked again for a while). */
  boolean oneCallRefused(Instant now) {
    Instant at = ONE_CALL_REFUSED.get(keyId + "@" + server);
    return at != null && at.plus(ONE_CALL_REFUSAL_MEMORY).isAfter(now);
  }

  void noteOneCallRefused(Instant now) {
    ONE_CALL_REFUSED.put(keyId + "@" + server, now);
  }

  void forgetOneCallRefusal() {
    ONE_CALL_REFUSED.remove(keyId + "@" + server);
  }

  /** Forgets every refusal (for tests). */
  static void forgetAllRefusals() {
    ONE_CALL_REFUSED.clear();
  }

  // ---------------------------------------------------------------- calls

  /** What a call gave: OpenWeatherMap's answer, when it was fetched, and whether from the cache. */
  record Got(JsonNode json, Instant at, boolean cached) {}

  /**
   * One GET: from the cache when an identical call was answered less than {@code ttl} ago, else
   * from OpenWeatherMap. A simulated node reads the cache but keeps nothing in it, and makes one
   * try.
   *
   * @param path under the server, such as {@code /data/2.5/weather}
   * @param query the parameters, without the key
   */
  Got get(String path, Map<String, String> query, Duration ttl, Instant now) throws NodeError {
    TreeMap<String, String> q = new TreeMap<>(query);
    String cacheKey = keyId + "|" + server + path + "?" + q;
    Cache.Found f =
        Cache.SHARED.get(cacheKey, ttl, now, !simulating(), () -> fetch(path, q));
    JsonNode json;
    try {
      json = JSON.readTree(f.json());
    } catch (RuntimeException e) {
      throw new NodeError("OpenWeatherMap's answer could not be read as JSON", e);
    }
    return new Got(json, f.at(), f.cached());
  }

  private String fetch(String path, Map<String, String> query) throws NodeError {
    KitRequest r = KitRequest.get(path);
    query.forEach(r::query);
    r.query("appid", key);
    String text;
    try (KitAnswer a = http.send(r)) {
      text = a.text();
    }
    // OpenWeatherMap puts its own status in "cod" (a number, or a string such as "200"): an
    // answer with 200 on the wire and anything else in "cod" is an error too.
    JsonNode body;
    try {
      body = JSON.readTree(text);
    } catch (RuntimeException e) {
      throw new NodeError("OpenWeatherMap's answer was not JSON");
    }
    String cod = body.path("cod").asString("");
    if (!cod.isEmpty() && !cod.equals("200") && body.isObject() && body.has("message")) {
      throw new NodeError(
          http.scrub("OpenWeatherMap did not carry out the call: " + cod + ": "
              + body.path("message").asString("")));
    }
    return text;
  }

  /**
   * OpenWeatherMap's error answer in its own words, for the kit ({@code errorWords}):
   * "OpenWeatherMap answered 404: city not found" from the answer's {@code message}; null (the
   * kit's own words) when it has none.
   */
  static String words(int status, String answer) {
    String m = message(answer);
    if (m == null) {
      return null;
    }
    String w = "OpenWeatherMap answered " + status + ": " + m;
    if (status == 401) {
      w +=
          ". Check the API key of the account service; a new key can take a couple of hours to"
              + " start working";
    }
    return w;
  }

  /** OpenWeatherMap's {@code message} in an error answer, or null. */
  static String message(String answer) {
    if (answer == null || answer.isBlank() || !answer.strip().startsWith("{")) {
      return null;
    }
    try {
      String d = JSON.readTree(answer).path("message").asString("").strip();
      return d.isEmpty() ? null : d;
    } catch (RuntimeException notJson) {
      return null;
    }
  }

  /** Whether the failure is OpenWeatherMap refusing the key (401). */
  static boolean keyRefused(CallFailed f) {
    return f.kind() == CallFailed.Kind.SIGN_IN_REFUSED && f.status() == 401;
  }

  /** A random salt for this process: fingerprints mean nothing outside it. */
  private static final byte[] SALT = new byte[32];

  static {
    new java.security.SecureRandom().nextBytes(SALT);
  }

  /**
   * What stands for the key in maps (the cache, the One Call refusals): an HMAC of the key with a
   * salt made for this process, never the key itself or a plain hash of it.
   */
  static String fingerprint(String key) {
    try {
      javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
      mac.init(new javax.crypto.spec.SecretKeySpec(SALT, "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(key.getBytes(StandardCharsets.UTF_8)), 0, 12);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  // ---------------------------------------------------------------- the client's life

  /** The node's one client, replaced when the account's settings change. */
  static final class Holder {
    private final String service;
    private Api api; // guarded by this
    private boolean stopped; // guarded by this

    Holder(String service) {
      this.service = service;
    }

    /**
     * The client for the settings as they are now, entered: leave it with {@link Use#close}.
     */
    Use take(NodeHost<?> host) throws NodeError {
      OpenWeatherMapAccount now = settings(host, service);
      synchronized (this) {
        if (stopped) {
          throw new NodeError(
              "The OpenWeatherMap node has stopped: nothing more is asked through the account"
                  + " service '"
                  + service
                  + "'");
        }
        Api before = api;
        if (before == null || !before.uses(now)) {
          api = make(host, now, service);
          if (before != null) {
            before.retire();
            host.log()
                .info(
                    "The OpenWeatherMap account service '"
                        + service
                        + "' changed: its new settings are used from now on");
          }
        }
        api.enter();
        return new Use(api);
      }
    }

    /** As the node stops: the client is closed once no message is using it. */
    void close() {
      Api a;
      synchronized (this) {
        stopped = true;
        a = api;
        api = null;
      }
      if (a != null) {
        a.retire();
      }
    }
  }

  /** One message's use of a client. */
  record Use(Api api) implements AutoCloseable {
    @Override
    public void close() {
      api.leave();
    }
  }

  private synchronized void enter() {
    inUse++;
  }

  private void leave() {
    boolean now;
    synchronized (this) {
      inUse--;
      now = retired && inUse == 0 && !closed;
      closed |= now;
    }
    if (now) {
      http.close();
    }
  }

  private void retire() {
    boolean now;
    synchronized (this) {
      retired = true;
      now = inUse == 0 && !closed;
      closed |= now;
    }
    if (now) {
      http.close();
    }
  }

  /** Whether it is closed (for tests). */
  synchronized boolean isClosed() {
    return closed;
  }

  @Override
  public void close() {
    retire();
  }
}
