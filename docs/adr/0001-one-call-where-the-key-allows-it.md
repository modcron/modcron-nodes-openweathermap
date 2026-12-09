# 0001 One Call where the key allows it, the free endpoints otherwise, in one result shape
**Status:** Accepted (design call, 9 Dec 2026; the maintainers may amend it)

**Context:** One Call 3.0 gives hourly and daily forecasts and alerts but needs a subscription; every key may use the
free current-weather and 3-hourly forecast endpoints. A flow author does not know, when building, which a key will be
allowed, and a key can gain or lose the subscription later.

**Decision:** *Source* defaults to *automatic*: try One Call; on a 401 from One Call itself (not from geocoding) use the
free endpoints, say so in the result's `notes`, and do not ask One Call again for that key for an hour. Both sources are
put in one shape (`Shape`), and the result's `source` says which was used. Daily forecast and alerts exist only with One
Call; the result says in `notes` when they could not be given. Rejected: a separate node for One Call (flows would
break when a subscription lapsed); asking One Call every time (an extra refused call for each message on the free plan,
which allows only 60 a minute); passing OpenWeatherMap's answers through unchanged (two shapes to handle in a flow).

**Consequences:** Results differ in detail by source (hourly against 3-hourly entries, `forecastStepHours` says which).
A key that gains the subscription is picked up within an hour, or at once by a restart.
