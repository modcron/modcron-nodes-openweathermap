// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * An OpenWeatherMap account: its API key, and the server it is reached at. The node names one;
 * nodes hold no key.
 */
@ServiceType(
    id = "openweathermap",
    name = "OpenWeatherMap account",
    description =
        "An OpenWeatherMap account, made at openweathermap.org. The OpenWeatherMap node asks"
            + " OpenWeatherMap for the weather with this account's API key. The free plan allows"
            + " 60 calls a minute; the node caches identical requests briefly so a flow stays"
            + " under it.",
    icon = "cloud")
public record OpenWeatherMapAccount(
    @Field(
            label = "API key",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "The key from your OpenWeatherMap account (API keys page). Kept in the server's encrypted"
                    + " secrets file; never shown again, never written to a log line, an error or a"
                    + " Modcron message. A new key can take a couple of hours to start working:"
                    + " until then OpenWeatherMap answers 401. A new key is used from the next"
                    + " call on, with no reset. One Call 3.0 needs its own subscription (the"
                    + " 'One Call by Call' plan, which has a free allowance); without it the node"
                    + " uses the free endpoints.")
        String apiKey,
    @Field(
            label = "API server",
            defaultValue = "\"" + OpenWeatherMapAccount.OPENWEATHERMAP + "\"",
            help =
                "Where the API is: OpenWeatherMap's own, "
                    + OpenWeatherMapAccount.OPENWEATHERMAP
                    + ", unless calls go through a gateway of your own. Put no key in it: it has"
                    + " its own field.")
        String apiServer) {

  /** OpenWeatherMap's own API server. */
  public static final String OPENWEATHERMAP = "https://api.openweathermap.org";

  /** The API server, OpenWeatherMap's own when none is set. */
  public String server() {
    return apiServer == null || apiServer.isBlank() ? OPENWEATHERMAP : apiServer.strip();
  }

  /** Without the key: for anything printed. */
  @Override
  public String toString() {
    return "OpenWeatherMapAccount[apiServer=" + server() + "]";
  }
}
