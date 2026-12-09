// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.openweathermap;

/** Help texts the OpenWeatherMap types share. */
final class Help {
  private Help() {}

  static final String ACCOUNT =
      "The OpenWeatherMap account to use. Create an OpenWeatherMap account service under"
          + " Services: it holds the API key. Nodes hold no key.";

  static final String NOT_TRIED =
      " Not yet tried against the real OpenWeatherMap: its tests run against a stand-in.";
}
