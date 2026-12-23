# Benchmarks

This page lists the measurements behind the speed changes in this project, how each one was made,
and what they do not show. Anything not listed here has not been measured.

**Setup.** One Windows 11 machine with an Intel Core Ultra 7 355 (8 cores) and 32 GB of RAM, running
Temurin 21.0.13. Each cold-install figure is a single run over a home internet connection, so network
speed moves it. Do not compare these numbers with results from another machine.

## Results

| What is measured | Before | After | Change |
|------------------|--------|-------|--------|
| Install, cold: download and verify every file | 130.8 s | 45.5 s | about 2.9x faster |
| Install, warm: every file already verified | 2.55 s | 0.77 s | about 3.3x faster |
| JVM startup (`java -version`, 6 GB heap) | 515 ms with `-XX:+AlwaysPreTouch` | 80 ms without it | about 435 ms saved |

"Before" is the launcher as it was before this change set. Its install loop downloaded one file at a
time and re-hashed every existing file on every start.

- The cold install is one run, with the verification cache cleared first.
- The warm install is one run with the cache in place. It includes two small metadata requests
  (Mojang's version manifest and Fabric's profile), so its time depends on network latency. It downloads
  no files.
- The first run after this change, before any cache exists, took 1.5 s. That run hashes the files in
  parallel, while the old code hashed them one at a time. That is the likely reason it beats the old
  warm time; it was not measured separately.
- The JVM figures are the median of seven runs each, with and without the flag. The runs were
  (ms): without, 88, 87, 77, 81, 76, 80, 77; with, 563, 515, 534, 524, 465, 454, 434.

## Why it is faster

- **Parallel downloads.** The installer fetches up to 8 files at once. The old installer fetched them one
  after another.
- **Verified files are not read again.** After a file is verified, the installer records its size,
  modification time, and hash in `%APPDATA%\Lickity\.lickity-verified`. A file whose size and
  modification time are unchanged is trusted without reading it. The old installer read and hashed every
  file on every start. The trade-off: a file changed in a way that keeps its size and modification time
  is not detected. Deleting the cache file forces a full re-verification.
- **No heap pre-touch.** The default JVM flags no longer include `-XX:+AlwaysPreTouch`. See
  [JVM_FLAGS.md](JVM_FLAGS.md).

## How to reproduce

Install timing. Run this from the `launcher` folder, with a JDK 21 as `JAVA_HOME`:

```powershell
$env:LICKITY_BENCH = "1"
$env:LICKITY_BENCH_OUT = "$PWD\bench.txt"
.\gradlew.bat cleanTest test --tests "dev.lickity.launcher.InstallBenchTests"
Get-Content .\bench.txt
```

Each run appends one line, `install_ms=<n> mods_ms=<n>`. Run it twice: the first run after a change
builds the verification cache, and the second shows the warm time. For a cold run, delete
`%APPDATA%\Lickity\minecraft` and `%APPDATA%\Lickity\.lickity-verified` first. A cold run downloads about
4,000 files and needs network access.

JVM startup. Use the flags in [JVM_FLAGS.md](JVM_FLAGS.md), without `-XX:+AlwaysPreTouch`, and a
6 GB heap (`-Xms6144m -Xmx6144m`). Run `java <flags> -version` seven times, with and without
`-XX:+AlwaysPreTouch`, and compare the median wall-clock times.

## Not measured

- **In-game performance.** FPS, frame time, tick time, and world load time have not been measured, before
  or after this change. The game has only been started to the title screen, with a placeholder account in
  Minecraft's demo mode. Playing in a world needs a signed-in Microsoft account, which was not available.
- **Launcher-to-game startup.** The time from pressing Play to the title screen has not been measured.
- **Gameplay speed-up.** The project goal was a 10x speed-up in startup and gameplay. These measurements
  do not show that. The install step is about 3x faster. The JVM figure is about 6x faster, but it times
  `java -version` alone, which is JVM initialization, not game startup.
