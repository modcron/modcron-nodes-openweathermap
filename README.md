# modcron-nodes-openweathermap

An [OpenWeatherMap](https://openweathermap.org) node for [Modcron](https://github.com/modcron): the current weather and the forecast for a city name, a city id or coordinates, in the units and language you choose. The words this plugin uses are in [GLOSSARY.md](GLOSSARY.md), and the decisions behind its less obvious rules are in [docs/adr/](docs/adr/).

| Plugin id | Node type | Service type |
|---|---|---|
| `modcron-nodes-openweathermap` | `openweathermap` | `openweathermap` |

**Status: beta.** Checked against a stand-in OpenWeatherMap only (it has the shapes OpenWeatherMap's documentation gives, and `api.openweathermap.org` is never called by the tests), to be confirmed with a real API key. Try it with a key of your own and tell us what you find.

**Plan limits:** OpenWeatherMap's free plan allows **60 calls a minute** (and 1,000 a day for One Call 3.0, which needs its own subscription). The node's cache keeps a busy flow under that. **Simulate spends one call** against the key's quota.

## The service: OpenWeatherMap account (`openweathermap`)

Get an API key from your OpenWeatherMap account (the *API keys* page). Under Services, create an **OpenWeatherMap account** service and pick it in the node's *Account* field. The node holds no key.

| Field | Meaning |
|---|---|
| API key | A secret field: kept in the server's encrypted secrets file, never shown again, never written to a log line, an error or a Modcron message. A new key can take a couple of hours to start working (OpenWeatherMap answers 401 until then). A new key is used from the next call on, with no reset. |
| API server | `https://api.openweathermap.org` unless calls go through a gateway of your own |

## The node: OpenWeatherMap (`openweathermap`)

One request per Modcron message; the weather is written at the *Result path* (default `payload.weather`) and the rest of the Modcron message is kept.

| Field | Meaning |
|---|---|
| Account | the OpenWeatherMap account service |
| Place by | `city name`, `city id` or `coordinates`; each place field takes `{{path}}` from the Modcron message, or a fixed value |
| City | `London`, or `London,GB` (with a country code, to be exact; in the US `Springfield,IL,US`) |
| City id | OpenWeatherMap's number for a city, such as `2643743` |
| Latitude, Longitude | decimal degrees |
| Show | `current`, `forecast`, or `current and forecast` |
| Units | `metric` (°C, m/s), `imperial` (°F, mi/h) or `standard` (kelvin, m/s) |
| Language | the language of the descriptions, by OpenWeatherMap's codes (`en`, `de`, `fr`, `pt_br`, `zh_cn` ...) |
| Forecast hours | 1 to 120 (default 24). One Call gives every hour, up to 48; the free endpoints every 3 hours, up to 120 |
| Daily days | 0 (none, the default) to 8 days of daily forecast. One Call only |
| Source | `automatic` (default), `One Call only` or `free endpoints only` |
| Cache seconds | 0 to 3600 (default 120) |
| Result path | where the weather goes; under `payload` |

### One Call, where the key allows it

With *Source* `automatic` the node uses [One Call 3.0](https://openweathermap.org/api/one-call-3), which needs its own subscription ("One Call by Call"; it has a free allowance), and falls back to the free current-weather and 5 day / 3 hour forecast endpoints when OpenWeatherMap answers that the key may not use it. A key refused by One Call is not asked there again for an hour. A city name is turned into coordinates with OpenWeatherMap's direct geocoding first (kept for a day). The result says which was used (`source`), and `notes` says what it could not give. *One Call only* makes a refusal an error; *free endpoints only* never asks One Call.

### The result

```json
{ "source": "one-call",
  "location": {"name": "London", "country": "GB", "state": "England", "latitude": 51.5085, "longitude": -0.1257,
               "timezone": "Europe/London", "utcOffsetSeconds": 0},
  "units": {"system": "metric", "temperature": "°C", "windSpeed": "m/s", "pressure": "hPa", "rainAndSnow": "mm", "visibility": "m"},
  "current": {"time": "2025-12-06T05:46:40Z", "temperature": 11.2, "feelsLike": 10.4, "pressure": 1012, "humidity": 81,
              "dewPoint": 8.1, "uvIndex": 0.3, "cloudiness": 75, "visibility": 10000,
              "windSpeed": 4.1, "windDirection": 250, "windGust": 7.2, "rain": 0.42, "snow": 0,
              "condition": {"id": 500, "main": "Rain", "description": "light rain", "icon": "10d"},
              "sunrise": "...", "sunset": "..."},
  "forecast": [ {"time": "...", "temperature": 10.0, "precipitationChance": 0.3, "rain": 0.2, "condition": {...}, ...} ],
  "forecastStepHours": 1,
  "daily": [ {"time": "...", "summary": "...", "temperature": {"morning": 7.5, "day": 12, "evening": 10, "night": 8, "min": 7, "max": 13}, ...} ],
  "alerts": [ {"sender": "Met Office", "event": "Yellow wind warning", "start": "...", "end": "...", "description": "...", "tags": ["Wind"]} ],
  "fetchedAt": "2026-12-09T10:00:00Z", "cached": false, "notes": [] }
```

Times are ISO 8601 in UTC. Fields OpenWeatherMap does not give are left out; `rain` and `snow` (mm) are 0 when it gave none. The free endpoints add `temperatureMin` and `temperatureMax` and have no `dewPoint`, `uvIndex`, `daily` or `alerts`.

### Caching

OpenWeatherMap's free plan allows 60 calls a minute and updates the weather about every 10 minutes. Identical requests (same key, place, units, language) are answered from a cache for *Cache seconds*, shared by every OpenWeatherMap node; requests made at the same time wait for the one call. The cache is small (256 answers, about 2 MB of text, the oldest going first), keeps no failure, and is lost when the server restarts. `cached` and `fetchedAt` in the result say how old the weather is.

### Failures and limits

- **Every failure is in words** on the error output, in OpenWeatherMap's own where it gave them: `OpenWeatherMap answered 404: city not found`, `OpenWeatherMap answered 401: Invalid API key ...`.
- **Every call is a read**, so it is tried again after a lost connection or a 502, 503 or 504. A 429 is waited out (up to 60 s) and tried again.
- **Answers** over 2 MB are refused in words; real ones are under 100 KB.
- **Simulate** asks OpenWeatherMap once for the weather (a real call: it counts against the key's quota, though nothing in OpenWeatherMap changes), with no waiting, nothing kept in the cache, and says in words what a real run would do when it is throttled.
- **The key** is never in an error, a log line or a result.

## How it is built

On the [plugin kit](https://github.com/modcron/modcron-plugin-kit) (Apache-2.0) for its HTTP calls and tests, **shaded into the jar and relocated** to `com.modcron.nodes.openweathermap.kit`. No other library is bundled: the Node API and Jackson come from the server. The jar records the Node API it was built for in `META-INF/modcron/node-api-version`. `mvn verify` builds and tests it, including a limit test at a 128 MB heap.

**Build:** needs Java 26 or newer and Maven, the Modcron Node API and the plugin kit in the local Maven repository, and the Modcron engine and test harness for the tests (see the plugin kit's README).

`release.sh` makes a GitHub release of the plugin, tagged `v<version>`, with its jar attached.

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Copyright 2026 Luumo Factory Limited. OpenWeather is a trademark of its owner; this plugin is not made or endorsed by them.
