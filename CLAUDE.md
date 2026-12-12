# fogged — development rules

Two rule sets apply to every change: **Power of Ten** for how code is written, and **Stupid and Dumb** for
what features do. A change that breaks a rule says so in its commit message and why; otherwise it is not
merged.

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
4. **Methods fit on one page: 60 lines at most.** That includes datagen. Split long tables into
   sections, or move them to data files.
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
4. **Features don't reach into each other.** A feature never changes how another feature behaves. Shared
   concepts have one owner that everything reads, for example one source for "how much murk is here".
5. **The player can see why.** Anything that changes the player's state (damage, effects, temperature,
   air, movement) or blocks an action they took shows its cause in the same tick: a tooltip, particle,
   sound or chat/action-bar message. A change that adds such an effect without one is not done.
6. **Optional mods only add.** Iris, Sodium, Create, Distant Horizons, Cold Sweat and the others may add
   to fogged. They never change the core behaviour, and fogged runs the same without them.
7. **Delete before you add.** A fix that removes code or a special case beats one that adds a new branch.
   Stop and raise it as a design problem, instead of patching, when a fix would:
    - add a check for another feature, mod or render pass by name;
    - work around the result of an earlier fix (its comment explains what the other fix broke);
    - draw or compute the same thing at a second stage to cover a gap at the first.
8. **Test the plain case in game.** Every feature is checked in vanilla plus fogged alone before any
   compat case.

## Checking a change

- Methods over 60 lines, loops without a cap, recursion: look for them in the diff before committing.
- `./gradlew build` passes with no new warnings.
- Run in game: once with fogged alone, then with the optional mods the change touches.
