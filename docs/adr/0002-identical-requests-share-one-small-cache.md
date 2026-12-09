# 0002 Identical requests share one small cache
**Status:** Accepted (design call, 9 Dec 2026; the maintainers may amend it)

**Context:** The free plan allows 60 calls a minute and a blocked key is answered 429 for a while. Weather changes about
every 10 minutes, and flows often ask for the same place on every message.

**Decision:** Answers are kept in one cache per plugin, shared by every node and keyed by key fingerprint, server, path
and parameters. The time kept is the node's *Cache seconds* (default 120, at most 3600, 0 for none), checked against the
age of an entry when it is read, so nodes with different settings can share it. It holds at most 256 answers and 2
million characters, the oldest going first, and keeps no answer over 400,000 characters or any failure. Identical
requests made at the same time wait for the one call. A place's coordinates are kept up to 24 hours. A simulated node
reads the cache but writes nothing to it. Rejected: a cache for each node (no saving across nodes); no limit on size
(the server's memory is shared, and it is proven at 128 MB); caching failures (a 429 or 5xx would outlive its cause).

**Consequences:** A flow can see weather up to *Cache seconds* old (`fetchedAt`, `cached`). The cache is lost when the
plugin is replaced or the server restarts. The key is never part of a cache key.
