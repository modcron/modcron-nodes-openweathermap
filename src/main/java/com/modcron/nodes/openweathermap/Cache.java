// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import com.modcron.node.NodeError;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Answers OpenWeatherMap gave, kept briefly, so identical requests (the same key, the same
 * address, the same query) cost one call: the free plan allows 60 a minute. Shared by every node
 * of the plugin. Bounded: at most {@link #MAX_ENTRIES} entries and {@link #MAX_CHARS} characters
 * in all (the oldest go first), and an answer larger than {@link #MAX_ENTRY_CHARS} is not kept.
 * Requests asked for at the same time that are identical wait for the one call in flight, then
 * all take its answer.
 */
final class Cache {
  /** The most entries kept. */
  static final int MAX_ENTRIES = 256;

  /** The most characters of answers kept in all. */
  static final long MAX_CHARS = 2_000_000;

  /** The largest answer kept, in characters. */
  static final int MAX_ENTRY_CHARS = 400_000;

  /** The longest a request waits for an identical one in flight. */
  static final Duration MAX_JOIN = Duration.ofSeconds(150);

  /** What loads an answer on a miss. */
  interface Loader {
    String load() throws NodeError;
  }

  /** An answer and when OpenWeatherMap gave it. */
  record Entry(String json, Instant at) {}

  /** What a lookup found: the answer, when it was fetched, and whether it came from the cache. */
  record Found(String json, Instant at, boolean cached) {}

  private final Object lock = new Object();
  // Oldest first: insertion order. Guarded by lock.
  private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
  private long chars; // guarded by lock
  private final ConcurrentHashMap<String, CompletableFuture<Entry>> inFlight =
      new ConcurrentHashMap<>();

  /** The one cache of this plugin. */
  static final Cache SHARED = new Cache();

  /**
   * The answer for this request: a kept one at most {@code ttl} old, else one loaded now (kept if
   * {@code keep}). With a zero {@code ttl} nothing is read, kept or joined.
   *
   * @param key what makes two requests identical (never holds the API key itself)
   * @param now the time, as the node's host says it
   */
  Found get(String key, Duration ttl, Instant now, boolean keep, Loader loader)
      throws NodeError {
    if (ttl.isZero() || ttl.isNegative()) {
      return new Found(loader.load(), now, false);
    }
    Entry e = fresh(key, ttl, now);
    if (e != null) {
      return new Found(e.json(), e.at(), true);
    }
    CompletableFuture<Entry> mine = new CompletableFuture<>();
    CompletableFuture<Entry> theirs = keep ? inFlight.putIfAbsent(key, mine) : null;
    if (theirs != null) {
      Found joined = join(theirs);
      // The call being waited for was cut short (its node stopped, say): not a failure of this
      // request, which makes its own call.
      return joined != null ? joined : new Found(loader.load(), now, false);
    }
    try {
      String json = loader.load();
      Entry made = new Entry(json, now);
      if (keep) {
        put(key, made);
      }
      mine.complete(made);
      return new Found(json, now, false);
    } catch (Throwable failed) {
      mine.completeExceptionally(failed);
      throw failed;
    } finally {
      if (keep) {
        inFlight.remove(key, mine);
      }
    }
  }

  /** The answer of the call in flight, or null when that call ended without an answer or a failure of its own. */
  private static Found join(CompletableFuture<Entry> theirs) throws NodeError {
    try {
      Entry e = theirs.get(MAX_JOIN.toSeconds(), TimeUnit.SECONDS);
      return new Found(e.json(), e.at(), true);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof NodeError n) {
        throw n;
      }
      return null;
    } catch (TimeoutException e) {
      throw new NodeError(
          "Waited " + MAX_JOIN.toSeconds() + " s for an identical request made at the same time");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NodeError("Stopped while waiting for an identical request made at the same time");
    }
  }

  private Entry fresh(String key, Duration ttl, Instant now) {
    synchronized (lock) {
      Entry e = entries.get(key);
      if (e == null) {
        return null;
      }
      if (e.at().plus(ttl).isAfter(now) && !e.at().isAfter(now.plusSeconds(1))) {
        return e;
      }
      return null;
    }
  }

  private void put(String key, Entry e) {
    if (e.json().length() > MAX_ENTRY_CHARS) {
      return;
    }
    synchronized (lock) {
      Entry old = entries.remove(key);
      if (old != null) {
        chars -= old.json().length();
      }
      entries.put(key, e);
      chars += e.json().length();
      Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
      while ((entries.size() > MAX_ENTRIES || chars > MAX_CHARS) && it.hasNext()) {
        Map.Entry<String, Entry> oldest = it.next();
        if (oldest.getValue() == e) {
          break;
        }
        chars -= oldest.getValue().json().length();
        it.remove();
      }
    }
  }

  /** How many entries are kept (for tests). */
  int size() {
    synchronized (lock) {
      return entries.size();
    }
  }

  /** How many characters are kept (for tests). */
  long chars() {
    synchronized (lock) {
      return chars;
    }
  }

  /** Forgets everything (for tests). */
  void clear() {
    synchronized (lock) {
      entries.clear();
      chars = 0;
    }
  }
}
