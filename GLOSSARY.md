# Glossary

The words this plugin uses in its code, help texts, errors and docs. Modcron's own words (node, flow, service, alarm,
simulated, working memory) mean what the Modcron Node API says they mean. The plugin kit's words (outage, refused
sign-in, no resend once sent, answer cap, try) mean what the [plugin kit's glossary](https://github.com/modcron/modcron-plugin-kit/blob/main/GLOSSARY.md) says.

**Account** — An OpenWeatherMap account, held by an OpenWeatherMap account service (`openweathermap`): its API key and
its API server. The node names the service and holds no key. _Avoid_: client, login.

**API key** — The secret OpenWeatherMap gives an account. It goes to OpenWeatherMap as the `appid` parameter of every
call, so it is a secret of the kit's client too, blanked wherever an address is written. It is never in an error, a log
line, an alarm, a payload or a cache entry's key (only an HMAC of it with a per-process salt is). _Avoid_: token, appid (in prose).

**Cache** — The answers OpenWeatherMap gave, kept briefly so identical requests cost one call. One per plugin, shared by
every node; bounded in entries and characters, the oldest going first. Never holds a failure. _Avoid_: memo, store.

**Cached** — In a result: the weather came from the cache, not from a call made for this Modcron message. `fetchedAt`
says when OpenWeatherMap gave it.

**Free endpoints** — OpenWeatherMap's current weather (`/data/2.5/weather`) and 5 day / 3 hour forecast
(`/data/2.5/forecast`), which every key may use. _Avoid_: free API, 2.5.

**Identical request** — Two calls with the same key, server, path and parameters (place, units, language, count). They
share one cache entry, and when made at the same time, one call.

**One Call** — OpenWeatherMap's One Call 3.0 API (`/data/3.0/onecall`): current weather, hourly and daily forecast and
alerts for coordinates. It needs its own subscription ("One Call by Call"); a key without it is answered 401.
_Avoid_: onecall, premium.

**Place** — Where the weather is asked for: a city name (optionally with a country code), a city id, or coordinates.

**Refused by One Call** — OpenWeatherMap answered 401 to a One Call call for a key. In *automatic* source the node
remembers it for an hour (per key) and uses the free endpoints meanwhile.

**Source** — Which API a result came from: `one-call` or `free` (the result's `source`). The node's *Source* field
chooses: *automatic* (One Call where the key allows it), *One Call only*, or *free endpoints only*.

**Weather** — What the node writes at its result path: the place, the units, `current`, `forecast` (an entry for each
hour from One Call, each 3 hours from the free endpoints), `daily` and `alerts` (One Call only), `fetchedAt`, `cached`
and `notes`. Same shape from either source.
