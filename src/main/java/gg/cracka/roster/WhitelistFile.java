package gg.cracka.roster;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.Bukkit;

/**
 * Keeps the names in the server's own whitelist.json filled in.
 *
 * <p>Why: Paper writes {@code "name": ""} when a plugin whitelists a player who is not online
 * ({@code OfflinePlayer.setWhitelisted(true)}), and its API has no way to pass the name
 * (tested on Paper 26.3-255, 2026-11-24, online and offline mode). So the name is written into the file and the
 * whitelist is reloaded in the same server tick, on the main thread, where every whitelist change happens one at a
 * time. Nothing is ever added or removed here: only the "name" of an entry that already exists is set.</p>
 */
final class WhitelistFile {
  static final Path FILE = Path.of("whitelist.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
  private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  /** One name change in whitelist.json. */
  record Change(UUID uuid, String before, String after, String why) { }

  /** One whitelist entry as the file has it (name may be blank). */
  record Entry(UUID uuid, String name) { }

  private WhitelistFile() { }

  /** Reads whitelist.json (read-only). Entries with a broken uuid are skipped. */
  static List<Entry> read() throws IOException {
    final List<Entry> out = new ArrayList<>();
    if (!Files.isRegularFile(FILE)) {
      return out;
    }
    for (final JsonElement el : JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonArray()) {
      final JsonObject o = el.getAsJsonObject();
      try {
        out.add(new Entry(UUID.fromString(o.get("uuid").getAsString()), o.has("name") && !o.get("name").isJsonNull() ? o.get("name").getAsString() : ""));
      } catch (final RuntimeException ignored) {
        // not a valid entry — leave it alone
      }
    }
    return out;
  }

  /**
   * Sets the name of existing entries. A blank name is always filled; a different name is only replaced when
   * {@code updateRenamed} is true. Main thread only.
   *
   * @param names uuid → the player's name (as the server shows it, Bedrock names with their Floodgate prefix)
   * @param backups folder for a copy of whitelist.json before the change (null = no copy)
   * @param keep how many copies to keep
   * @param changeLog file the changes are added to (null = none)
   */
  static List<Change> setNames(final Map<UUID, String> names, final boolean updateRenamed, final String why,
                               final Path backups, final int keep, final Path changeLog, final Logger log) throws IOException {
    if (!Bukkit.isPrimaryThread()) {
      throw new IllegalStateException("whitelist.json may only be changed on the main thread");
    }
    final List<Change> changes = new ArrayList<>();
    if (names.isEmpty() || !Files.isRegularFile(FILE)) {
      return changes;
    }
    final String original = Files.readString(FILE, StandardCharsets.UTF_8);
    final JsonArray arr = JsonParser.parseString(original).getAsJsonArray();
    for (final JsonElement el : arr) {
      final JsonObject o = el.getAsJsonObject();
      final UUID uuid;
      try {
        uuid = UUID.fromString(o.get("uuid").getAsString());
      } catch (final RuntimeException ex) {
        continue;
      }
      final String want = names.get(uuid);
      if (want == null || want.isBlank()) {
        continue;
      }
      final String have = o.has("name") && !o.get("name").isJsonNull() ? o.get("name").getAsString() : "";
      if (have.equals(want) || (!have.isBlank() && !updateRenamed)) {
        continue;
      }
      o.addProperty("name", want);
      changes.add(new Change(uuid, have, want, why));
    }
    if (changes.isEmpty()) {
      return changes;
    }
    if (backups != null) {
      Files.createDirectories(backups);
      Files.writeString(backups.resolve("whitelist_" + LocalDateTime.now().format(STAMP) + ".json"), original, StandardCharsets.UTF_8);
      prune(backups, keep);
    }
    final Path tmp = FILE.resolveSibling("whitelist.json.roster-tmp");
    Files.writeString(tmp, GSON.toJson(arr), StandardCharsets.UTF_8);
    try {
      Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (final IOException ex) {
      Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
    }
    Bukkit.reloadWhitelist(); // same tick: the server's in-memory whitelist now has the names too
    final StringBuilder sb = new StringBuilder();
    final String now = LocalDateTime.now().format(LOG_TIME);
    for (final Change c : changes) {
      log.info("whitelist name " + c.uuid() + ": " + (c.before().isBlank() ? "(blank)" : "'" + c.before() + "'") + " → '" + c.after() + "' (" + c.why() + ")");
      sb.append(now).append("  ").append(c.uuid()).append("  '").append(c.before()).append("' -> '").append(c.after()).append("'  ").append(c.why()).append('\n');
    }
    if (changeLog != null) {
      Files.createDirectories(changeLog.getParent());
      Files.writeString(changeLog, sb.toString(), StandardCharsets.UTF_8,
        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
    }
    return changes;
  }

  private static void prune(final Path dir, final int keep) {
    try (Stream<Path> s = Files.list(dir)) {
      final List<Path> old = s.filter(p -> p.getFileName().toString().startsWith("whitelist_") && p.getFileName().toString().endsWith(".json"))
        .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
        .skip(Math.max(1, keep)).toList();
      for (final Path p : old) {
        Files.deleteIfExists(p); // only our own copies in plugins/MoriRoster/backups
      }
    } catch (final IOException ignored) {
      // a copy we couldn't delete is harmless
    }
  }
}
