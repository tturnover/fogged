# Config migration

Fogged upgrades config files written by any older version of the mod, back to v0.3a. The work is done by
`src/main/java/com/fogged/ConfigMigration.java`.

Without it, NeoForge deletes every key its spec no longer has and resets every value whose type changed. Each
rename since the first release would silently put a player's setting back to its default.

## When it runs

`ConfigMigration.run()` is called from both mod entry points, just before each registers its config:

- `Fogged` calls it before `registerConfig(COMMON, ...)`.
- `FoggedClient` calls it before `registerConfig(CLIENT, ...)`.

A static flag makes it run once per launch, whichever entry point comes first. NeoForge reads the files only
after mod construction, so the migration always sees them first.

It reads `config/fogged-common.toml` and, on a client, `config/fogged-client.toml`. On a fresh install
neither file exists and it does nothing.

## What it does

1. **Collect strays.** Every value in a file that sits at no key of that file's spec is taken out. Values under
   `planeColor` or `foamColor` that are still hex strings are taken out too. Strays are keyed by their
   last name; old key names never repeat across sections or files.
2. **Rename.** Strays named in `RENAMED` are turned into their new keys (table below).
3. **Move.** Any other stray whose name the common or client spec still has is moved to that key's current
   path, in the right file. This covers keys moved between sections, and the visual settings that lived in
   the common file before the client config was split off.
4. **Write carefully.** A value is written only if the new key is not already set to a valid value, and
   only if the spec accepts it. Numbers are first coerced to the type of the spec's default, since TOML reads
   `5` and `5.0` as different types.
5. **Drop.** Strays that are neither renamed nor known are deleted and logged. `DROPPED` gives some of them
   a reason to print. Sections left empty are removed.
6. **Save.** Only files that changed are written.

NeoForge then loads the files as usual, filling in any keys still missing and adding comments.

### Rules that keep it safe

- **Old defaults are not carried.** A renamed key whose value equals its old default is skipped, so the new
  key keeps its new default. Renames with a `null` old default are always carried.
- **Old built-in transform rules are not carried.** The coal ore, copper and moss rules that the old lists
  shipped with now come from the built-in datapacks `coal_remover`, `copper_oxidation` and `moss_scourch`.
  `OLD_DEFAULTS` filters them out so they do not run twice. A player's own rules are kept.
- **It is idempotent.** It only touches keys the specs do not have, so an up-to-date file is left alone.
- **It fails soft.** Any exception is logged as a warning, and the files are left for NeoForge.
- **Servers have no client file.** On a dedicated server, client settings found in the common file are
  removed, not moved.

## Renamed and converted keys

| Old key | New key | Conversion | Old default (skipped) |
| --- | --- | --- | --- |
| `planeRed`, `planeGreen`, `planeBlue`, `planeAlpha` | `planeColor` | Four 0-255 numbers to one ARGB int. Missing channels use 64, 128, 64, 255. | none |
| `planeColor` (hex string) | `planeColor` | `RRGGBBAA` string to ARGB int. A 6-digit string gets alpha FF. | none |
| `foamColor` (hex string) | `foamColor` | Same as `planeColor`. | none |
| `breathHeight` | `planeHeightSchedule` | One height `h` becomes `["0=h"]`. | `100.0` |
| `overdayOffset` | `overdayOffsetNoon`, `overdayOffsetMidnight` | List `[noon, midnight]` split. | `[0.0, 4.0]` |
| `depthScalingStep` | `depthScalingBlocks`, `depthScalingPercent` | List `[blocks, percent]` split. | `[10.0, 5.0]` |
| `renderVapor` | `vaporStrength` | `false` becomes `0.0`. | `true` |
| `pillarTopVariance` | `pillarTopMin`, `pillarTopMax` | `v` becomes `-v` and `v`. | `20` |
| `mobSuffocationEnabled` | `mobSuffocation` | Same value. | `true` |
| `mobsEnabled` | `mobSuffocation` | `false` (old master switch for mobs) becomes `false`. | `true` |
| `murkDrag` | `sableMurkDrag` | Same value. | `2.0` |
| `submergeWorld` | `enableWorldChanges` | Same value. | `true` |
| `submergeSkip` | `worldChangeSkip` | Same value. | `5` |
| `blockTransforms`, `silentTransforms`, `recipeTransforms`, `itemTransforms` | `transforms` | Merged into one list (see below). | old built-in rules filtered |

### Transform lists

The four old lists are merged in this order: block, silent, recipe, item.

- `blockTransforms`: a rule ending in `|jei` was shown in JEI. The flag is stripped. A rule without it was
  hidden, so it gets ` !silent`.
- `silentTransforms`: every rule gets ` !silent`.
- `recipeTransforms` and `itemTransforms`: carried as they are.

`@depth` suffixes keep their meaning. Lines the current parser (`RuleEntries.parseTransform`) rejects are
dropped. If nothing is left after removing the old built-in rules, `transforms` keeps its new default.

## Dropped keys

Every other removed key is deleted with the log line
`Fogged: dropped old config setting <key>`. These print a reason:

| Key | What to do instead |
| --- | --- |
| `flipFog` | Nothing: the murk's fog is always drawn under the surface. |
| `deviceSnuffing` | Turn off the built-in datapack `fogged:device_snuffing` in the world's datapack list. |
| `plantScouring` | Turn off `fogged:plant_scouring` the same way. |
| `mushroomSurvival` | Turn off `fogged:mushroom_survival` the same way. |

Fine-tuning knobs that became fixed constants at their old defaults are dropped the same way, with
`it is fixed now` in the log when a rename led to one. These include the dither distances, vapour sheets
and colour offsets, mote range and drift, march steps, foam reach, `fogStartRaise`, `depthScaling`
(`depthScalingPercent = 0` turns scaling off), the pocket pressure and scan settings, the Sable spin drag
and probe count, and the finer pillar shape settings.

Other dropped keys include the removed lurker, fog eye, foggy grass and fog moss settings, the old compressor
tuning keys, render stage keys (`planeStage`, `vaporStage`, ...), `transformDroppedItems`,
`distantHorizonsCompat` and `snuffColdSweatDevices`.

## Log output

Every action is logged at INFO by `com.fogged.ConfigMigration`:

```
Fogged: carried old config setting over to murk.worldChangeSkip = 7
Fogged: dropped old config setting flipFog: the murk's fog is always drawn under the surface now
Fogged: dropped old config setting foo = bar: not a value it takes now
```

After the migration, NeoForge may still log `Configuration file ... is not correct` and save a `.bak`
copy. That is normal: it is adding the keys the old file never had.

## Adding a rename or removal

When a config key is renamed, split, retyped or removed, update `ConfigMigration` in the same commit.

- **Moved to another section or file, same name:** nothing to do. Step 3 finds it by name.
- **Renamed, same meaning:** `renamed("oldKey", oldDefault, "newKey");`
- **One list split into several keys:** `split("oldKey", List.of(...oldDefault), "newA", "newB");`
- **Anything else:** `rename("oldKey", oldDefault, (value, strays, out) -> out.accept("newKey", converted));`
  `strays` holds every other old value, for conversions that need several old keys.
- **Same name, new type:** add the key to `CONVERTED` and handle the old type in `convert`.
- **Removed:** nothing is required. Add a `DROPPED` entry if players need to be told where it went.
- **Built-in rules moved to a datapack:** add them to `OLD_DEFAULTS`.

Pass `null` as the old default only when every old value should be carried.

Old key names must stay unique across both specs and all past versions. Stray matching is by last name only.

## Testing a migration

1. Stop every running dev client first. A running game's config watcher rewrites `run/config` without
   migrating, which spoils the test.
2. Back up `run/config/fogged-common.toml` and `fogged-client.toml`.
3. Write an old-style `fogged-common.toml` and delete `fogged-client.toml`.
4. Launch the client, then grep `run/logs/latest.log` for `ConfigMigration` and check the written files.
5. Restore the backups.

To find old keys and their defaults, walk the history of `Config.java`:

```
git log --format=%h -- src/main/java/com/fogged/Config.java
git show <commit>:src/main/java/com/fogged/Config.java | grep -n -B4 -A4 'define\w*("<key>"'
```
