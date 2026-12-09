package gg.cracka.roster;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Mori Roster — keeps the names in whitelist.json filled in and up to date (Cracka 2026-11-24 22:31:
 * "having names on the whitelist is a good thing, especially for server managers and owners").
 *
 * <p>Fills blank names when a player logs in, updates names of players who renamed, fills every blank it can with
 * {@code /roster fill} or on a timer (from what the server already knows, then optional Mojang / GeyserMC lookups),
 * lists / checks / exports the whitelist. It never adds or removes a whitelist entry.</p>
 */
public final class MoriRosterPlugin extends JavaPlugin implements Listener, TabCompleter {
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm");

  /** What the plugin has seen of a player (plugins/MoriRoster/players.json). */
  static final class Seen {
    String name = "";
    String edition = "java";
    String firstSeen = "";
    String lastSeen = "";
  }

  private final Map<UUID, Seen> seen = new ConcurrentHashMap<>();
  private final AtomicBoolean lookupRunning = new AtomicBoolean();
  private Lookups lookups;
  private String bedrockPrefix = ".";
  private boolean replaceSpaces = true;
  private int scanTask = -1;

  @Override
  public void onEnable() {
    this.saveDefaultConfig();
    this.loadSeen();
    this.applySettings();
    Bukkit.getPluginManager().registerEvents(this, this);
    final var cmd = this.getCommand("roster");
    if (cmd != null) {
      cmd.setExecutor(this);
      cmd.setTabCompleter(this);
    }
    // first pass shortly after start, when every plugin has loaded
    Bukkit.getScheduler().runTaskLater(this, () -> this.scan(null, false, "startup"), 20L * 10);
  }

  @Override
  public void onDisable() {
    this.saveSeen();
  }

  private void applySettings() {
    this.reloadConfig();
    this.lookups = new Lookups(this.getPluginMeta().getVersion(),
      this.getConfig().getString("lookups.java_url", "https://api.minecraftservices.com/minecraft/profile/lookup/{uuid}"),
      this.getConfig().getString("lookups.bedrock_url", "https://api.geysermc.org/v2/xbox/gamertag/{xuid}"));
    this.readFloodgate();
    if (this.scanTask != -1) {
      Bukkit.getScheduler().cancelTask(this.scanTask);
      this.scanTask = -1;
    }
    final long minutes = Math.max(0, this.getConfig().getLong("scan_minutes", 30));
    if (minutes > 0) {
      this.scanTask = Bukkit.getScheduler().runTaskTimer(this, () -> this.scan(null, false, "timer"), 20L * 60 * minutes, 20L * 60 * minutes).getTaskId();
    }
  }

  /** Floodgate's own name rules (plugins/floodgate/config.yml: username-prefix, replace-spaces); defaults "." / true. */
  private void readFloodgate() {
    final Path f = this.getDataFolder().toPath().getParent().resolve("floodgate").resolve("config.yml");
    this.bedrockPrefix = ".";
    this.replaceSpaces = true;
    if (Files.isRegularFile(f)) {
      final YamlConfiguration y = YamlConfiguration.loadConfiguration(f.toFile());
      this.bedrockPrefix = y.getString("username-prefix", ".");
      this.replaceSpaces = y.getBoolean("replace-spaces", true);
    }
  }

  // ------------------------------------------------------------------ logins

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPreLogin(final AsyncPlayerPreLoginEvent e) {
    if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
      return;
    }
    final UUID uuid = e.getUniqueId();
    final String name = e.getName();
    this.record(uuid, name);
    // after every other plugin (a link plugin may have just whitelisted this player), on the main thread
    Bukkit.getScheduler().runTask(this, () -> this.fillOne(uuid, name, "login"));
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onJoin(final PlayerJoinEvent e) {
    final Player p = e.getPlayer();
    this.record(p.getUniqueId(), p.getName());
    this.fillOne(p.getUniqueId(), p.getName(), "join");
  }

  private void record(final UUID uuid, final String name) {
    final String now = LocalDateTime.now().format(DAY);
    final Seen s = this.seen.computeIfAbsent(uuid, k -> new Seen());
    if (s.firstSeen.isEmpty()) {
      s.firstSeen = now;
    }
    s.lastSeen = now;
    s.name = name;
    s.edition = Lookups.isBedrock(uuid) ? "bedrock" : "java";
    Bukkit.getScheduler().runTask(this, this::saveSeen);
  }

  private void fillOne(final UUID uuid, final String name, final String why) {
    if (!this.getConfig().getBoolean("fill_on_login", true) || name == null || name.isBlank()) {
      return;
    }
    try {
      this.write(Map.of(uuid, name), why);
    } catch (final IOException | RuntimeException ex) {
      this.getLogger().warning("could not update whitelist.json for " + name + ": " + ex.getMessage());
    }
  }

  private List<WhitelistFile.Change> write(final Map<UUID, String> names, final String why) throws IOException {
    final Path data = this.getDataFolder().toPath();
    final boolean backups = this.getConfig().getBoolean("backups.enabled", true);
    return WhitelistFile.setNames(names, this.getConfig().getBoolean("update_renamed", true), why,
      backups ? data.resolve("backups") : null, this.getConfig().getInt("backups.keep", 20),
      this.getConfig().getBoolean("change_log", true) ? data.resolve("roster.log") : null, this.getLogger());
  }

  // ------------------------------------------------------------------ fill everything it can

  /**
   * Fills blank (and, with update_renamed, out-of-date) names from what the server already knows: online players,
   * players.json, usercache.json, player data. Then, if allowed, looks the rest up online (off the main thread).
   */
  private void scan(final CommandSender who, final boolean forceOnline, final String why) {
    final List<WhitelistFile.Entry> entries;
    try {
      entries = WhitelistFile.read();
    } catch (final IOException | RuntimeException ex) {
      this.tell(who, "§cCan't read whitelist.json: " + ex.getMessage());
      return;
    }
    final Map<UUID, String> cache = this.userCache();
    final Map<UUID, String> known = new HashMap<>();
    final List<UUID> unknown = new ArrayList<>();
    final boolean renamed = this.getConfig().getBoolean("update_renamed", true);
    for (final WhitelistFile.Entry en : entries) {
      final String best = this.bestKnownName(en.uuid(), cache);
      if (best != null && (en.name().isBlank() || (renamed && !best.equals(en.name())))) {
        known.put(en.uuid(), best);
      } else if (best == null && en.name().isBlank()) {
        unknown.add(en.uuid());
      }
    }
    int fixed = 0;
    try {
      fixed = this.write(known, why).size();
    } catch (final IOException | RuntimeException ex) {
      this.tell(who, "§cCould not write whitelist.json: " + ex.getMessage());
    }
    final boolean online = forceOnline || this.getConfig().getBoolean("lookups.enabled", true);
    this.tell(who, "§aRoster: " + entries.size() + " whitelisted · " + fixed + " name(s) filled from this server"
      + (unknown.isEmpty() ? " · no blanks left" : " · " + unknown.size() + " never seen here" + (online ? " → looking up online…" : " (online lookups off)")));
    if (online && !unknown.isEmpty()) {
      this.lookupOnline(unknown, who, why);
    }
  }

  private String bestKnownName(final UUID uuid, final Map<UUID, String> cache) {
    final Player p = Bukkit.getPlayer(uuid);
    if (p != null) {
      return p.getName();
    }
    final Seen s = this.seen.get(uuid);
    if (s != null && !s.name.isBlank()) {
      return s.name;
    }
    final String c = cache.get(uuid);
    if (c != null && !c.isBlank()) {
      return c;
    }
    final OfflinePlayer op = Bukkit.getOfflinePlayer(uuid);
    final String n = op.hasPlayedBefore() ? op.getName() : null;
    return n == null || n.isBlank() ? null : n;
  }

  /** usercache.json in the server folder (read-only). */
  private Map<UUID, String> userCache() {
    final Map<UUID, String> out = new HashMap<>();
    final Path f = Path.of("usercache.json");
    if (!Files.isRegularFile(f)) {
      return out;
    }
    try {
      for (final JsonElement el : JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonArray()) {
        final JsonObject o = el.getAsJsonObject();
        try {
          out.put(UUID.fromString(o.get("uuid").getAsString()), o.get("name").getAsString());
        } catch (final RuntimeException ignored) {
          // skip a broken line
        }
      }
    } catch (final IOException | RuntimeException ignored) {
      // no cache → nothing from here
    }
    return out;
  }

  private void lookupOnline(final List<UUID> todo, final CommandSender who, final String why) {
    if (!this.lookupRunning.compareAndSet(false, true)) {
      this.tell(who, "§7Online lookups are already running.");
      return;
    }
    final boolean doJava = this.getConfig().getBoolean("lookups.java", true);
    final boolean doBedrock = this.getConfig().getBoolean("lookups.bedrock", true);
    final int max = Math.max(1, this.getConfig().getInt("lookups.max_per_run", 30));
    final long gap = Math.max(250, this.getConfig().getLong("lookups.delay_ms", 1200));
    Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
      final Map<UUID, String> found = new LinkedHashMap<>();
      int tried = 0;
      int failed = 0;
      for (final UUID u : todo) {
        if (tried >= max) {
          break;
        }
        final boolean bedrock = Lookups.isBedrock(u);
        if ((bedrock && !doBedrock) || (!bedrock && !doJava)) {
          continue;
        }
        tried++;
        try {
          if (bedrock) {
            final String tag = this.lookups.bedrock(u);
            if (tag != null && !tag.isBlank()) {
              found.put(u, this.bedrockPrefix + (this.replaceSpaces ? tag.replace(' ', '_') : tag));
            }
          } else {
            final String n = this.lookups.java(u);
            if (n != null && !n.isBlank()) {
              found.put(u, n);
            }
          }
        } catch (final Exception ex) {
          failed++;
          this.getLogger().fine("lookup " + u + ": " + ex.getMessage());
        }
        try {
          Thread.sleep(gap);
        } catch (final InterruptedException ie) {
          Thread.currentThread().interrupt();
          break;
        }
      }
      final int triedF = tried;
      final int failedF = failed;
      Bukkit.getScheduler().runTask(this, () -> {
        this.lookupRunning.set(false);
        int fixed = 0;
        try {
          fixed = this.write(found, why + " (online lookup)").size();
        } catch (final IOException | RuntimeException ex) {
          this.tell(who, "§cCould not write whitelist.json: " + ex.getMessage());
        }
        this.tell(who, "§aRoster online lookups: " + triedF + " asked · " + found.size() + " found · " + fixed + " filled"
          + (failedF > 0 ? " · §e" + failedF + " no answer (offline or not reachable)" : "")
          + (todo.size() > triedF ? " §7· " + (todo.size() - triedF) + " left for the next run" : ""));
      });
    });
  }

  // ------------------------------------------------------------------ /roster

  @Override
  public boolean onCommand(final CommandSender s, final Command c, final String label, final String[] a) {
    final String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
    switch (sub) {
      case "list" -> this.list(s);
      case "check" -> this.check(s);
      case "fill" -> this.scan(s, a.length > 1 && "online".equalsIgnoreCase(a[1]), "fill command");
      case "export" -> this.export(s);
      case "reload" -> {
        this.applySettings();
        s.sendMessage("§aMori Roster reloaded (Bedrock prefix '" + this.bedrockPrefix + "', spaces → _ " + this.replaceSpaces + ").");
      }
      default -> {
        s.sendMessage("§bMori Roster §7" + this.getPluginMeta().getVersion() + " — keeps whitelist names filled in");
        s.sendMessage("§e/roster list §7— everyone on the whitelist, with Java / Bedrock and last seen");
        s.sendMessage("§e/roster check §7— blank names, renamed players, never seen, duplicates");
        s.sendMessage("§e/roster fill §7[online] — fill every name it can now");
        s.sendMessage("§e/roster export §7— CSV of the whitelist in plugins/MoriRoster/exports");
        s.sendMessage("§e/roster reload §7— re-read config.yml");
      }
    }
    return true;
  }

  private void list(final CommandSender s) {
    final List<WhitelistFile.Entry> entries;
    try {
      entries = WhitelistFile.read();
    } catch (final IOException | RuntimeException ex) {
      s.sendMessage("§cCan't read whitelist.json: " + ex.getMessage());
      return;
    }
    s.sendMessage("§bWhitelist: §f" + entries.size() + " player(s)");
    for (final WhitelistFile.Entry en : entries) {
      final Seen sn = this.seen.get(en.uuid());
      final String ed = Lookups.isBedrock(en.uuid()) ? "§dBedrock" : "§aJava";
      final String nm = en.name().isBlank() ? "§c(no name) §7" + en.uuid() : "§f" + en.name();
      s.sendMessage(" " + nm + " §8· " + ed + " §8· §7" + (sn == null ? "not seen by Roster yet" : "last seen " + sn.lastSeen));
    }
  }

  private void check(final CommandSender s) {
    final List<WhitelistFile.Entry> entries;
    try {
      entries = WhitelistFile.read();
    } catch (final IOException | RuntimeException ex) {
      s.sendMessage("§cCan't read whitelist.json: " + ex.getMessage());
      return;
    }
    final Map<UUID, String> cache = this.userCache();
    final List<String> blank = new ArrayList<>();
    final List<String> renamed = new ArrayList<>();
    final List<String> never = new ArrayList<>();
    final Map<String, Integer> dup = new HashMap<>();
    for (final WhitelistFile.Entry en : entries) {
      final String best = this.bestKnownName(en.uuid(), cache);
      if (en.name().isBlank()) {
        blank.add(best == null ? en.uuid().toString() : en.uuid() + " (can fill: " + best + ")");
      } else if (best != null && !best.equals(en.name())) {
        renamed.add(en.name() + " → " + best);
      }
      if (best == null && !this.seen.containsKey(en.uuid())) {
        never.add(en.name().isBlank() ? en.uuid().toString() : en.name());
      }
      if (!en.name().isBlank()) {
        dup.merge(en.name().toLowerCase(Locale.ROOT), 1, Integer::sum);
      }
    }
    final List<String> dups = dup.entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey).toList();
    s.sendMessage("§bRoster check: §f" + entries.size() + " whitelisted");
    s.sendMessage((blank.isEmpty() ? "§a✔" : "§e!") + " blank names: " + blank.size() + (blank.isEmpty() ? "" : " §7" + blank));
    s.sendMessage((renamed.isEmpty() ? "§a✔" : "§e!") + " renamed since added: " + renamed.size() + (renamed.isEmpty() ? "" : " §7" + renamed));
    s.sendMessage("§7· never seen on this server: " + never.size() + (never.isEmpty() ? "" : " " + never));
    s.sendMessage((dups.isEmpty() ? "§a✔" : "§c!") + " same name twice: " + dups.size() + (dups.isEmpty() ? "" : " §7" + dups));
    if (!blank.isEmpty() || !renamed.isEmpty()) {
      s.sendMessage("§7Fix: §e/roster fill §7(add §eonline §7to look up players never seen here)");
    }
  }

  private void export(final CommandSender s) {
    try {
      final List<WhitelistFile.Entry> entries = WhitelistFile.read();
      final Path dir = this.getDataFolder().toPath().resolve("exports");
      Files.createDirectories(dir);
      final Path f = dir.resolve("whitelist_" + LocalDateTime.now().format(FILE_STAMP) + ".csv");
      final StringBuilder sb = new StringBuilder("name,uuid,edition,first_seen,last_seen\n");
      for (final WhitelistFile.Entry en : entries) {
        final Seen sn = this.seen.get(en.uuid());
        sb.append(csv(en.name())).append(',').append(en.uuid()).append(',').append(Lookups.isBedrock(en.uuid()) ? "bedrock" : "java").append(',')
          .append(sn == null ? "" : csv(sn.firstSeen)).append(',').append(sn == null ? "" : csv(sn.lastSeen)).append('\n');
      }
      Files.writeString(f, sb.toString(), StandardCharsets.UTF_8);
      s.sendMessage("§aExported " + entries.size() + " player(s) → §f" + this.getDataFolder().getName() + "/exports/" + f.getFileName());
    } catch (final IOException | RuntimeException ex) {
      s.sendMessage("§cExport failed: " + ex.getMessage());
    }
  }

  private static String csv(final String v) {
    return v.contains(",") || v.contains("\"") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
  }

  @Override
  public List<String> onTabComplete(final CommandSender s, final Command c, final String alias, final String[] a) {
    if (a.length == 1) {
      return List.of("list", "check", "fill", "export", "reload").stream().filter(x -> x.startsWith(a[0].toLowerCase(Locale.ROOT))).toList();
    }
    if (a.length == 2 && "fill".equalsIgnoreCase(a[0])) {
      return List.of("online");
    }
    return List.of();
  }

  private void tell(final CommandSender who, final String msg) {
    if (who != null) {
      who.sendMessage(msg);
    } else {
      this.getLogger().info(msg.replaceAll("§.", ""));
    }
  }

  // ------------------------------------------------------------------ players.json

  private Path seenFile() {
    return this.getDataFolder().toPath().resolve("players.json");
  }

  private void loadSeen() {
    final Path f = this.seenFile();
    if (!Files.isRegularFile(f)) {
      return;
    }
    try {
      final JsonObject o = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
      for (final Map.Entry<String, JsonElement> e : o.entrySet()) {
        try {
          this.seen.put(UUID.fromString(e.getKey()), GSON.fromJson(e.getValue(), Seen.class));
        } catch (final RuntimeException ignored) {
          // skip a broken line
        }
      }
    } catch (final IOException | RuntimeException ex) {
      this.getLogger().warning("players.json unreadable (" + ex.getMessage() + ") — starting fresh, the old file is kept as players.json.bad");
      try {
        Files.copy(f, f.resolveSibling("players.json.bad"), StandardCopyOption.REPLACE_EXISTING);
      } catch (final IOException ignored) {
        // nothing else to do
      }
    }
  }

  private synchronized void saveSeen() {
    try {
      Files.createDirectories(this.getDataFolder().toPath());
      final JsonObject o = new JsonObject();
      this.seen.forEach((k, v) -> o.add(k.toString(), GSON.toJsonTree(v)));
      final Path tmp = this.seenFile().resolveSibling("players.json.tmp");
      Files.writeString(tmp, GSON.toJson(o), StandardCharsets.UTF_8);
      Files.move(tmp, this.seenFile(), StandardCopyOption.REPLACE_EXISTING);
    } catch (final IOException ex) {
      this.getLogger().warning("could not save players.json: " + ex.getMessage());
    }
  }
}
