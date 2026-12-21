# Profiling Lickity with spark

Use this workflow to find a real hot spot, then decide whether it needs a patch. Don't write
patches based on guesses. Profile first, change one thing, and profile again.

## 1. Capture a report

spark ships in the Lickity pack (`pack/mods/spark.pw.toml`). Commands differ between the
client and server builds. Check the in-game help for your spark version before you start.

In the client:

```text
/sparkc profiler start
```

Play the scene that feels slow for 30–60 seconds, then stop:

```text
/sparkc profiler stop
```

Some spark versions also accept a timed run, such as `/sparkc profiler --timeout 60`.
Run `/sparkc help` if these don't work.

spark then prints a link to the report. **Before you share the link, check what it contains.**
Reports can include your server address and other players' names. Don't post a report publicly
unless you have removed that information or have the server owner's permission.

## 2. Read the report

Start with the **threads** view and the **top methods** list.

- **Self time** is the time spent inside a method itself, not in the methods it calls. This is
  usually the most useful column. A method with high self time is doing work itself.
- **Total time** includes callees. Use it to find which subsystem is expensive, such as
  rendering, chunk meshing, or entity ticking.
- Look at the **thread** (client render thread vs. server tick thread) before you act on a
  hot spot. Work on the render thread drops FPS. Work on the tick thread causes lag spikes.
- Check **GC activity** too. Allocation-heavy code causes GC pauses that look like stutter.

Write down:

1. the top 3–5 methods by self time,
2. the subsystem each belongs to,
3. the percentage of the frame or tick they take.

If no method takes more than about 5% of the frame, don't write a patch. The gain won't be
noticeable.

## 3. Choose the patch type

| Hot spot looks like | Patch type | Example |
|---------------------|------------|---------|
| The same expensive computation runs every tick with the same inputs | **Cache** the result and invalidate when an input changes | Cache a lookup keyed by position |
| Cosmetic work runs more often than anyone can see | **Throttle** it to every N ticks | Rain splashes (Lickity's example patch) |
| Work is repeated across a whole structure when only one block changed | **Incremental**: re-check only the affected region | Re-validate a multiblock only when a nearby block changes |
| Work scales with entity or particle count | **Cap** the count | Particle limit (Phase 2) |

Pick the smallest change that removes the hot spot. Never change game logic to save time.
A patch that alters what the game computes, such as hit detection, inventory, or block state,
is out of scope for Lickity.

## 4. Write the patch

- Follow the example in `core-mod/src/main/java/com/lickity/core/compat/minecraft/RainSplashThrottleMixin.java`.
- Target vanilla code exactly. Check the method name and descriptor with `javap -p` against the
  mapped jar. A wrong descriptor fails at runtime, not at build.
- If the patch targets another mod, put it under `com.lickity.core.compat.<modid>` and register
  it in `CompatRegistry`. See [COMPAT_PATCHES.md](COMPAT_PATCHES.md).
- Make the default setting match vanilla, so nothing changes until the user opts in.

## 5. Verify

1. Capture a spark report **before** the change, with the same scene and settings.
2. Apply the patch and build with `./gradlew build` in `core-mod/`.
3. Capture a second report with the same scene.
4. Compare the self time of the target method and the frame or tick time. Also confirm the
   output looks the same. For cosmetic patches, check that nothing visible breaks.
5. Keep the patch only if the gain is measurable and the behavior is unchanged.
