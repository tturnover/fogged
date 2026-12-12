# fogged — development rules

Three rule sets apply to every change: **Power of Ten** for how code is written, **Stupid and Dumb** for
what features do, and **Game design** for how they fit vanilla and Create. A change that breaks a rule says
so in its commit message and why; otherwise it is not merged.

Existing code predates these rules. Code you touch moves toward the rules; code you don't touch is left
alone until its own cleanup.

Rendering code has its own rules in `.claude/rules/rendering.md`.

## Power of Ten (NASA/JPL, adapted to Java and NeoForge)

Gerard Holzmann's rules for safety-critical C, translated where Java differs. Each rule keeps its original
number.

1. **Simple control flow.** No recursion: walk trees, flood fills and searches with an explicit queue or
   stack. No labelled `break`/`continue`. No exceptions for control flow. Nesting at most 3 levels deep;
   return early instead.
2. **Every loop has a fixed upper bound.** `while` and `do` loops carry a named constant cap
   (`MAX_STEPS`, `MAX_NODES`) and stop when they hit it. No `while (true)`, no `for (;;)`. A BFS over blocks
   has a node limit, not "until the queue is empty".
3. **No allocation in hot paths.** Render, per-frame, per-tick and per-block code reuses objects and
   buffers made at init or resource reload. No `new`, boxing, streams, lambdas capturing state, or string
   building inside those paths. (Java cannot ban allocation outright, so the rule covers the hot paths.)
4. **Methods fit on one page: 60 lines at most, files 500.** That includes datagen and shaders. Split long
   tables into sections or data files, and a long class into classes that each do one part of its job.
5. **At least two checks per non-trivial method.** Validate inputs and state invariants. Checks fail loudly
   in dev (`assert`, run with `-ea`) and degrade safely in release: a render or tick path never crashes a
   player's game, it logs once and skips the work.
6. **Smallest possible scope.** Declare variables where they are used. No mutable `static` state shared
   between features; each piece of shared state has one owning class and is read through it.
7. **Check every return value, validate every parameter.** Handle `null`, empty `Optional`, `false` from
   `setBlock`, missing registry entries and failed shader loads at the call site. Public methods check their
   arguments.
8. **Limit metaprogramming.** In GLSL, `#define` is for constants only, no function-like macros, and an
   `#include` never depends on what was defined before it. In Java, mixins are the preprocessor: use one
   only where no event or API exists. Each mixin states why in a comment, and every `require = 0` is
   covered by `MixinHealthCheck`. No reflection.
9. **One level of indirection.** No call chains like `a.b().c().d()`; hold each step in a named local.
   Lambdas and method references only for event, registry and callback hookups, never as general control
   flow.
10. **Zero warnings.** Compile with all javac warnings on, and fix each one or suppress it at the smallest
    scope with a reason. Shader compile warnings count. The CI build must pass.

## Stupid and Dumb (features and players)

A player should never need to read the code, the config or a wiki to understand what fogged is doing.

1. **One feature, one sentence.** If a player can't explain what a feature does in one sentence, it is too
   complicated. Cut it down before adding it.
2. **Defaults just work.** A fresh install with no config edits plays correctly, with every optional mod
   present or absent.
3. **A config option has to earn its place.** Add one only for a real player request or a compatibility
   need. Each option does exactly one thing, its name says what, and it works in every combination with
   the others. If two options conflict, remove one. The direction is fewer options, not more.
4. **Features connect through items, not code.** Features link up for the player through shared items,
   tags and recipes (see Game design). In code, a feature never changes how another feature behaves, and
   shared concepts have one owner that everything reads, for example one source for "how much murk is here".
5. **The player can see why.** Anything that changes the player's state (damage, effects, temperature,
   air, movement) or blocks an action they took shows its cause in the same tick: a tooltip, particle,
   sound or chat/action-bar message. A change that adds such an effect without one is not done.
6. **Optional mods only add.** Iris, Sodium, Create, Distant Horizons, Cold Sweat and the others may add
   to fogged. They may swap a recipe input for their own item (Game design rule 6), but never change what a
   feature does, and fogged runs the same without them.
7. **Delete before you add.** A fix that removes code or a special case beats one that adds a new branch.
   Outside the compat classes (where checking a mod by name is their job), stop and raise it as a design
   problem, instead of patching, when a fix would:
    - add a check for another feature, mod or render pass by name;
    - work around the result of an earlier fix (its comment explains what the other fix broke);
    - draw or compute the same thing at a second stage to cover a gap at the first.
8. **Test the plain case in game.** Every feature is checked in vanilla plus fogged alone before any
   compat case.

## Game design (fit Minecraft and Create, connect everything)

fogged should feel like one game with vanilla and Create, not a mod bolted on: shared materials, one
tooltip voice, nothing duplicated. Raspberry Flavoured is the reference for how far that goes.

1. **Survival first, vanilla tiers are the spine.** Every block and item is obtainable in survival without
   commands, except admin tools for map makers and server owners (the zone wand and the fog clearing and fog
   depth markers), which are creative-only like vanilla's light block. Vanilla's tiers (wood to netherite;
   Create's andesite and brass when Create is loaded) stay as they are. fogged materials never make vanilla
   tool or armour types: no fogged pickaxe, axe, shovel, hoe, sword or vanilla-shaped armour.
2. **Three lines of unique gear, one per roadmap stage.** fogged's tools, weapons and armour are unique
   items, not vanilla-style tier sets (gear types, rule 3, are the only sets by material), and come in
   three lines:
    - **Base** (Stand alone): easy to make from the start, from vanilla materials by tag, like the fog
      walker (copper, glass, leather).
    - **First of tools** (Plant takeover): needs fogged resources from fog biomes and underground
      structures.
    - **Tools of smiths** (Garden): needs resources from the under-bedrock world.

   Every item in every line:
    - does one job tied to a fogged mechanic that no vanilla tool does, with a limit that is part of how it
      works, not just a durability number (the fog walker's filter clogs);
    - has stats at or below the vanilla tier its materials are level with, so it is picked for its job,
      never as a stat upgrade;
    - takes an existing equipment slot and can have its own model, following the art rules.
3. **fogged gear types: material × specialisation.** Some unique gear is a type, such as gloves: one item
   shape, made in each fogged material and each specialisation.
    - Gloves come in combat, gardening and mining. One mining glove covers mining, chopping and
      shovelling.
    - Types are made only from fogged materials (rule 4), so they start in the First of tools line.
      Vanilla and Create materials can't make them.
    - The material sets the level (stats and durability, matching the vanilla tier it is level with) and
      adds its niche. The specialisation sets the job.
    - Covering several vanilla tools in one item costs something: slower than the dedicated vanilla tool
      at the same level, less durability, or both. A glove is never strictly better than the tool it
      replaces.
    - A new type gets the same structure: a short, fixed list of specialisations, each with one job.
4. **New materials come from fogged's world.** A new material exists only because a fogged place makes
   it: the murk, fog biomes, underground structures, or the under-bedrock world and its creatures.
    - Each has one source a player can name: mined there, grown or farmed there, or dropped by a creature
      living there. It also has a use in that ecosystem besides gear (building, a machine, food, a mob).
    - Each is level with one vanilla tier, as a side-grade: the same strength, plus one niche the tier's
      own material doesn't have (a property, an effect, a use in the murk), at a cost the vanilla option
      doesn't have (durability, enchantability, speed, rarity). Raspberry Flavoured's rose gold, level
      with iron with built-in silk touch, is the model.
    - Overworld fogged materials feed First of tools and sit level with the lower and middle tiers.
      Under-bedrock materials feed Tools of smiths and sit level with the top tiers; the strongest come
      from the Garden's toughest creatures, as a material drop, never a finished item.
    - fogged materials make fogged gear only, never vanilla tool or armour types (rule 1).
    - Each gets a `c:` tag (`c:ingots/<name>`, `c:gems/<name>`) so recipes and other mods can use it.
    - Record its source, the tier it is level with, its niche and its palette in the material list in
      `.claude/rules/art.md` when it is added.
5. **One world logic.** Whatever the murk or the world does to a material, it does to everything made
   of it: placed blocks, dropped items, held and worn gear, machines. Copper oxidises in the fog, so copper
   gear oxidises there too, and waxing that protects a copper block protects the gear.
    - Interactions come from one rule list that every form reads, the way `ScourRules` drives both
      `FogScour` (placed blocks) and `ItemScour` (dropped items). No per-item special cases.
    - A new material or item states its interactions when it is added: with the murk, water, fire and
      whatever else fogged changes.
    - An exception needs a reason the player can see in game (Stupid and Dumb rule 5), such as a coating
      shown in its texture and tooltip.
6. **Nothing duplicated.** If vanilla has the item, recipes use it. If Create has it (plates, casings,
   shafts, alloys), recipes use Create's when Create is loaded and a vanilla stand-in without it; fogged
   never adds its own second version.
7. **Recipes and behaviour take tags.** Inputs are tags (any log, any plank, any iron plate), never one
   mod's block. Recipes, loot tables, tags, worldgen and advancements are data files a datapack can change.
8. **One tooltip voice.** Every fogged item, and every section fogged adds to another mod's item, uses
   `FoggedTooltip`'s Create-style format: a summary, then "When …" behaviour lines with highlighted key
   words. No second tooltip style.
9. **Taught in game.** Each mechanic is taught by its tooltip and one guiding advancement that fires when
   the player first meets it and says what to try next. Advancements guide; there is no quest book, and
   nothing needs a wiki or JEI.
10. **Respect the world's settings.** Hostile effects scale with difficulty and stop on Peaceful.
    World-altering behaviour from mobs obeys `mobGriefing`. World-wide behaviour that a server owner
    controls is a gamerule or a server config, never a client config.
11. **Respect accessibility options.** Screen effects (fog pulses, flashes, darkening, distortion) scale
    with vanilla's Distortion Effects, Darkness Effect and FOV Effects sliders, and with Hide Lightning
    Flashes. Information is never carried by colour alone.
12. **Every sound has a subtitle**, and every block has a fitting sound type.
13. **Readable mobs.** A mob's silhouette says what it is, its attacks are telegraphed before they land,
    and each mob adds one mechanic the player learns.
14. **Redstone is deterministic.** Blocks that interact with redstone behave the same every time, in any
    orientation, and update their neighbours the way vanilla blocks do.

Art rules for textures and models are in `.claude/rules/art.md`.

## Comments

Good code describes itself: names and small methods say what it does. A comment says only why, in two
sentences at most, and never retells what the code already shows. What was tried, what broke and how it
was found go in the commit message, not in the code.

## Checking a change

- Methods over 60 lines, files over 500, loops without a cap, recursion, comments over two sentences: look for them in
  the diff before committing.
- `./gradlew build` passes with no new warnings.
- Run in game: once with fogged alone, then with the optional mods the change touches.
