# Recommended JVM flags

These flags are for running Minecraft 1.21.1 with the Lickity pack. They are a starting
point, not a guarantee. Results depend on your RAM, CPU, and the mods you run. Test each
change against your own frame times (F3 or spark) before keeping it.

## Java version

Minecraft 1.21.1 requires **Java 21**. Use a Temurin 21 build from Adoptium (Prism Launcher
can download one for you). Newer Java versions may work, but 21 is the version this pack is
tested against.

## Full command line

```text
-Xms6G -Xmx6G
-XX:+UnlockExperimentalVMOptions
-XX:+UseG1GC
-XX:+ParallelRefProcEnabled
-XX:MaxGCPauseMillis=200
-XX:+DisableExplicitGC
-XX:G1NewSizePercent=30
-XX:G1MaxNewSizePercent=40
-XX:G1HeapRegionSize=8M
-XX:G1ReservePercent=20
-XX:G1HeapWastePercent=5
-XX:G1MixedGCCountTarget=4
-XX:InitiatingHeapOccupancyPercent=15
-XX:G1MixedGCLiveThresholdPercent=90
-XX:G1RSetUpdatingPauseTimePercent=5
-XX:SurvivorRatio=32
-XX:+PerfDisableSharedMem
-XX:MaxTenuringThreshold=1
```

## Memory

| Flag | Meaning | Recommendation |
|------|---------|----------------|
| `-Xms6G` | Initial heap size | Set equal to `-Xmx` so the heap never resizes at runtime. Use `-Xms4G` on 8 GB machines. |
| `-Xmx6G` | Maximum heap size | 4–6 GB is enough for this pack. Leave at least 4 GB of system RAM free for the OS and other apps. Going above about 8 GB rarely helps and can make GC pauses longer. |

## G1 garbage collector

| Flag | What it does |
|------|--------------|
| `-XX:+UnlockExperimentalVMOptions` | Required before some of the `G1*` tuning flags below are accepted. |
| `-XX:+UseG1GC` | Selects the G1 collector, the default on modern Java. Stated explicitly so the setting does not change between Java versions. |
| `-XX:+ParallelRefProcEnabled` | Processes references (weak and soft) in parallel during GC. Reduces pause time on multi-core CPUs. |
| `-XX:MaxGCPauseMillis=200` | Target maximum pause time. G1 adjusts its work to try to meet this. It is a goal, not a hard limit. |
| `-XX:+DisableExplicitGC` | Ignores calls to `System.gc()` from code. Mods that call it would otherwise cause full stop-the-world pauses. |
| `-XX:+AlwaysPreTouch` | **Not used.** Touches every heap page when the JVM starts, which slows startup. On one test machine with a 6 GB heap it added about 0.4 s to JVM startup (see [BENCHMARKS.md](BENCHMARKS.md)). Add it only if your own frame times show a benefit. |
| `-XX:G1NewSizePercent=30` | Minimum share of the heap used for young-generation objects. A larger young generation means fewer collections. |
| `-XX:G1MaxNewSizePercent=40` | Maximum share of the heap for the young generation. Caps how large it can grow. |
| `-XX:G1HeapRegionSize=8M` | Size of each G1 region. 8 MB suits a 4–8 GB heap. Must be a power of two between 1 and 32 MB. |
| `-XX:G1ReservePercent=20` | Keeps 20% of the heap free so evacuation does not fail during a collection. |
| `-XX:G1HeapWastePercent=5` | Stops mixed collections once reclaimable garbage falls below 5% of the heap. |
| `-XX:G1MixedGCCountTarget=4` | Spreads old-region cleanup over about four mixed collections, which keeps each pause short. |
| `-XX:InitiatingHeapOccupancyPercent=15` | Starts concurrent marking earlier, at 15% heap occupancy. Keeps the heap from filling up before cleanup starts. |
| `-XX:G1MixedGCLiveThresholdPercent=90` | Allows mixed collections to include regions that are up to 90% live. Lets cleanup reclaim more memory per pause. |
| `-XX:G1RSetUpdatingPauseTimePercent=5` | Limits the share of each pause spent updating remembered sets. |
| `-XX:SurvivorRatio=32` | Makes survivor spaces small relative to Eden. Most short-lived game objects die young, so this suits Minecraft. |
| `-XX:MaxTenuringThreshold=1` | Promotes objects to the old generation after one collection. Reduces copying of long-lived objects. |

## Other flags

| Flag | What it does |
|------|--------------|
| `-XX:+PerfDisableSharedMem` | Stops the JVM from writing performance counters to a shared memory file. Avoids a small amount of disk and I/O overhead. |

## Caveats

- The G1 values above come from long-standing community tuning for Minecraft. Check them with
  spark's GC report on your own machine.
- Do not copy flags from random sources into the same launch. Conflicting GC options can
  prevent the JVM from starting.
- The Lickity launcher applies these flags automatically. It sets `-Xms` and `-Xmx` to the same
  value, taken from its memory setting. The defaults are in
  `launcher/src/main/kotlin/dev/lickity/launcher/config/AppConfig.kt`. The settings page has an
  override field for extra arguments.
