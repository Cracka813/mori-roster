package gg.cracka.roster;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

/**
 * Online name lookups for whitelist entries the server has never seen (off the main thread only).
 *
 * <ul>
 *   <li>Java: Mojang {@code GET https://api.minecraftservices.com/minecraft/profile/lookup/<uuid>} → {@code name}
 *       (Minecraft Wiki "Mojang API"; whole API limited to 600 requests / 10 minutes).</li>
 *   <li>Bedrock: GeyserMC Global API {@code GET https://api.geysermc.org/v2/xbox/gamertag/<xuid>} → {@code gamertag}
 *       (only players in Geyser's cache). The xuid is the low 64 bits of the Floodgate UUID. The server name is then
 *       Floodgate's {@code username-prefix} + gamertag, spaces → '_' when {@code replace-spaces} is on.</li>
 * </ul>
 */
final class Lookups {
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build();
  private final String userAgent;
  private final String javaUrl;
  private final String bedrockUrl;

  Lookups(final String version, final String javaUrl, final String bedrockUrl) {
    this.userAgent = "MoriRoster/" + version + " (+https://morimc.com)";
    this.javaUrl = javaUrl;
    this.bedrockUrl = bedrockUrl;
  }

  static boolean isBedrock(final UUID u) {
    return u.getMostSignificantBits() == 0L; // Floodgate UUIDs: 00000000-0000-0000-xxxx-xxxxxxxxxxxx
  }

  static String xuid(final UUID u) {
    return Long.toUnsignedString(u.getLeastSignificantBits());
  }

  /** The Java name, or null (not found / no answer). */
  String java(final UUID u) throws Exception {
    final JsonObject o = this.get(this.javaUrl.replace("{uuid}", u.toString().replace("-", "")));
    return o != null && o.has("name") ? o.get("name").getAsString() : null;
  }

  /** The Bedrock gamertag (without prefix), or null. */
  String bedrock(final UUID u) throws Exception {
    final JsonObject o = this.get(this.bedrockUrl.replace("{xuid}", xuid(u)));
    return o != null && o.has("gamertag") ? o.get("gamertag").getAsString() : null;
  }

  private JsonObject get(final String url) throws Exception {
    final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
      .header("User-Agent", this.userAgent).header("Accept", "application/json").GET().build();
    final HttpResponse<String> r = this.http.send(req, HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() == 204 || r.statusCode() == 404) {
      return null;
    }
    if (r.statusCode() != 200) {
      throw new IllegalStateException("HTTP " + r.statusCode());
    }
    final JsonElement el = JsonParser.parseString(r.body());
    return el.isJsonObject() ? el.getAsJsonObject() : null;
  }
}
