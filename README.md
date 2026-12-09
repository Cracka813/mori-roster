# Mori Roster

**Keeps the names in your server's `whitelist.json` filled in and up to date, for Java and Bedrock (Geyser / Floodgate) players.**

Free for everyone. Made by **Cracka | Cracka FPV** (Mori Gaming · morimc.com). License: MIT + Commons Clause. You can use, change and share it, but **never sell it**. See [License](#license).

**Download:** [newest release](https://github.com/Cracka813/mori-roster/releases/latest) · **Quick setup:** [`SETUP.txt`](SETUP.txt) (install, commands, settings) · **Website:** [morimc.com](https://morimc.com)

---

## The problem it fixes

When a plugin or bot whitelists a player who is **not online**, Paper saves them in `whitelist.json` with an **empty name**. Discord link bots, website sign-ups and whitelist plugins all do this:

```json
{ "uuid": "59934c3c-bb60-4e38-9fc6-72871ccf4b28", "name": "" }
```

The player can still join, because the whitelist matches by ID. But `/whitelist list` shows a blank, for example:

```
There are 2 whitelisted player(s): ,
```

So as the owner you can't see who's on your own whitelist. We tested this on Paper 26.3 (build 255), in online and offline mode. Paper's plugin API has no way to pass the name along.

Mori Roster writes the real name into that entry, so your whitelist reads like a list of players again.

## What it does
- **Fills blank names when a player logs in.** This works for Java and Bedrock players. Bedrock names include Floodgate's prefix, e.g. `.Steve`.
- **Updates renamed players.** If someone changed their Minecraft name, their entry updates the next time they log in.
- **Fills everything it can at once:** `/roster fill`. It first uses what your server already knows: online players, its own records, `usercache.json` and player data.
- **Online lookups (optional).** These cover players your server has never seen:
  - **Java:** Mojang's profile lookup by UUID.
  - **Bedrock:** GeyserMC's Global API, gamertag by XUID. It only finds players Geyser has seen before.
  - Only the player's ID is sent. Lookups are rate-limited, and you can switch them off.
- **Runs by itself.** It does one pass 10 seconds after the server starts, then one every 30 minutes (configurable).
- **`/roster list`:** everyone on the whitelist, marked Java or Bedrock, with when they were last seen.
- **`/roster check`:** finds blank names, renamed players, players never seen on this server, and the same name listed twice.
- **`/roster export`:** saves a CSV (name, uuid, edition, first seen, last seen) for your records or a spreadsheet.
- **Safe:**
  - It **never adds or removes anyone**. It only sets the name of an entry that already exists.
  - It saves a copy of `whitelist.json` before every change and keeps the last 20.
  - Every change is written to `roster.log`.
  - Changes happen on the server's main thread, and the whitelist is reloaded in the same tick, so nothing gets lost or duplicated.
- **Works alongside other plugins.** If another plugin already wrote the name, Roster sees it and does nothing. There are no duplicate entries.

## Requirements
- **Paper 26.x** (built and tested on Paper 26.3 builds 255 and 270) with **Java 25**. Paper 26.x itself needs Java 25.
- **Optional: Geyser + Floodgate** for Bedrock players. Roster reads Floodgate's own `username-prefix` and `replace-spaces` settings.

## Install
1. Download `MoriRoster-<version>.jar` from the [Releases page](https://github.com/Cracka813/mori-roster/releases/latest).
2. Put it in your server's `plugins/` folder.
3. Restart the server. Don't use `/reload`.
4. Check the console. About 10 seconds after start you'll see a line like this:
   ```
   [MoriRoster] Roster: 9 whitelisted · 2 name(s) filled from this server · no blanks left
   ```
5. In game or in the console, run `/roster check`.

That's it. There's nothing to set up.

## Commands
All commands need `moriroster.admin`, which ops have by default. All of them also work from the console.

| Command | What it does |
|---|---|
| `/roster` | Help |
| `/roster list` | Everyone on the whitelist: name (or `(no name)` + ID), Java / Bedrock, last seen |
| `/roster check` | Blank names, renamed players, never seen on this server, duplicate names, and how to fix them |
| `/roster fill` | Fill every name it can now (from this server, plus online lookups if `lookups.enabled`) |
| `/roster fill online` | Same, and always look up players never seen here |
| `/roster export` | CSV in `plugins/MoriRoster/exports/whitelist_<date>_<time>.csv` |
| `/roster reload` | Re-read `config.yml` and Floodgate's name settings |

## Settings (`plugins/MoriRoster/config.yml`)
| Setting | Default | Meaning |
|---|---|---|
| `fill_on_login` | `true` | Fill a blank name when that player logs in |
| `update_renamed` | `true` | Update the name of players who renamed |
| `scan_minutes` | `30` | Fill everything it can every N minutes. `0` = off. It also runs once 10 seconds after start. |
| `lookups.enabled` | `true` | Online lookups on the startup and timer passes. `/roster fill online` always looks up. |
| `lookups.java` / `lookups.bedrock` | `true` | Which lookups to use |
| `lookups.max_per_run` | `30` | Lookups per run. Mojang allows 600 per 10 minutes for its whole API. |
| `lookups.delay_ms` | `1200` | Wait between lookups |
| `backups.enabled` / `backups.keep` | `true` / `20` | Copies of `whitelist.json` in `plugins/MoriRoster/backups/` |
| `change_log` | `true` | Every change goes in `plugins/MoriRoster/roster.log` |

## Files it keeps
| File | What |
|---|---|
| `plugins/MoriRoster/players.json` | Name, Java/Bedrock, first seen and last seen for each player that logged in. Used for names and the export. |
| `plugins/MoriRoster/roster.log` | Each name change: time, player ID, old name → new name, and why (login, fill, online lookup) |
| `plugins/MoriRoster/backups/` | `whitelist.json` copies, the newest 20 |
| `plugins/MoriRoster/exports/` | Your CSV exports |

## FAQ
**Will it add people to my whitelist or let anyone in?**
No. It only fills in the name of an entry that's already there. Who can join is still decided by the server and your other plugins.

**Does it work in offline mode?**
Yes. Names come from logins and the server's own files. The online lookups only help on online-mode servers.

**What about a whitelist plugin that keeps its own list?**
Roster only touches the server's own `whitelist.json`.

**A Bedrock name was not found online.**
GeyserMC only knows players who have joined a Geyser server before. Roster fills it in the moment that player logs in.

**How do I undo a change?**
Every change is in `roster.log`, and the copy from before it is in `backups/`. To restore one: copy it over `whitelist.json`, then run `whitelist reload`.

## Build from source
You need a JDK 25 and a Paper 26.x server folder that has been started once (for its `versions/` and `libraries/`). Then run:
```
py -3 tools\build.py --server "C:\path\to\paper-server"
python3 tools/build.py --server /opt/minecraft
```
The jar is written to `build/MoriRoster-<version>.jar`.

## License
**MIT License + Commons Clause.** The full text is in [`LICENSE`](LICENSE).
- **You can:** use it on any server, including ones that take donations or sell ranks. You can also change it and share it.
- **You must:** keep the `LICENSE` file and the copyright line in every copy you share.
- **You can't:** sell Mori Roster, a changed copy of it, or a paid service whose value is mainly Mori Roster.

© 2026 Cracka | Cracka FPV — Lance "Cracka" Baxley. Part of the Cracka | Cracka FPV Software Suite.
