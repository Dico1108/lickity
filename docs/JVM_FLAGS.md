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
-XX:-CreateCoredumpOnCrash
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
| `-XX:+PerfDisableSharedMem` | Stops the JVM from writing performance counters to a shared memory file. Avoids a small amount of disk and I/O overhead. The launcher always sets it, even when the Extra JVM arguments field leaves it out, because the file would hold the command line and so the sign-in token. A `-XX:-PerfDisableSharedMem` that you type is removed. |
| `-XX:-CreateCoredumpOnCrash` | Turns off the JVM's crash dumps. A crash dump holds the whole process memory, which includes the sign-in token. On Windows the dump is a minidump, `hs_err_pid*.mdmp`. The launcher always sets this flag, removes a typed `+CreateCoredumpOnCrash` or `+CreateMinidumpOnCrash`, and deletes crash dumps in the game folder at the same times it redacts crash reports (see [AUTH.md](AUTH.md)). |

## Options the launcher removes

The launcher leaves some options out of the game's command line, so the game never receives them. Saving the settings
writes the cleaned text to disk, and loading the settings cleans it in memory. The settings page lists what was removed.
Pressing Play also leaves the options out. The launch log then shows `Left out of the JVM options:` followed by what it
removed from the field's current text, including text you have not saved yet. Play does not change the field. An empty
field, or one whose options are all removed, uses the launcher's defaults.

The launcher sets these options itself, or they could load code, send the sign-in token to another server or to a file,
or open a network port. A value that belongs to a removed flag is removed with it, except for the four module options in
the list below, which keep a plain-name value. The notes show `<value>` in its place, so a path is not repeated there. An
option written as one piece, such as `-Dname=value`, is shown whole:

- memory and boot options: `-Xmx`, `-Xms`, `-Xbootclasspath`, `-Xrun`, `-XX:MaxHeapSize`, `-XX:InitialHeapSize`
- agents: `-javaagent:`, `-agentlib:`, `-agentpath:`
- class and module paths: `-cp` and `-classpath` (with their value), `--class-path`, `-jar` (with its value), `-p`, `--module-path`, `--upgrade-module-path`, `--patch-module`, `--add-modules`, `-m`, `--module`, `--source`, `-d`, `--describe-module`, `-Djava.class.path`, `-Djdk.boot.*`, `-Djdk.module.*`. The module options `--add-exports`, `--add-opens`, `--add-reads`, and `--limit-modules` are kept with their value when the value is a plain name, such as `java.base/sun.nio.ch`. For any other value only the flag is removed, and the next item is checked on its own. The `=` forms of `--class-path`, `--module-path`, `--upgrade-module-path`, `--patch-module`, `--add-modules`, `--module`, `--source`, and `--describe-module` are removed as one item each. The `=` form of a module option, such as `--add-opens=java.base/java.lang=ALL-UNNAMED`, is kept whole, because it has no separate value to check.
- argument files: `@file`
- words that are not options: a word that does not start with `-` is removed, because the JVM would read it as the main class and the launch would fail. Options are split at spaces, so `-Djava.io.tmpdir=D:/Game Temp` keeps only `-Djava.io.tmpdir=D:/Game`, and `Temp` is removed, so the property becomes `-Djava.io.tmpdir=D:/Game`. Use a path without spaces.
- quoted options: any option that contains a double quote. The Java launcher on Windows removes the quote characters before the JVM reads the options, so `-"javaagent:agent.jar"` would reach the JVM as `-javaagent:agent.jar`.
- crash-handler commands and option files: `-XX:OnError`, `-XX:OnOutOfMemoryError`, `-XX:VMOptionsFile`, `-XX:Flags=`
- files the JVM could write, which would include the command line and so the sign-in token: heap dumps (`-XX:HeapDump*`, `-XX:+HeapDump*`), the JVM error file (`-XX:ErrorFile`, and `-XX:+ErrorFileTo*`, which sends the report to the output instead), performance data (`-XX:+PerfDataSaveToFile`, `-XX:PerfDataSaveFile`, and `-XX:-PerfDisableSharedMem`, which turns the performance data file back on; the launcher always sets `-XX:+PerfDisableSharedMem`), the VM log (`-XX:+LogVMOutput`, `-XX:LogFile`), compilation logs (`-XX:+LogCompilation`, which writes `hotspot_pid<n>.log` into the game folder), flight recordings (`-XX:StartFlightRecording`, `-XX:FlightRecorderOptions`), and crash dumps (`-XX:+CreateCoredumpOnCrash`, and the obsolete `-XX:+CreateMinidumpOnCrash`, which write the whole process memory). The JVM accepts the on/off switches in this list only with `+` or `-` (for example `-XX:+LogVMOutput`). A `=true` spelling is rejected, so it cannot be used to get around the list.
- unified logging that records the command line: `-Xlog` options that select the `all` or `arguments` tags at info, debug, or trace level, for example `-Xlog:all=info:file=log.txt`. Other `-Xlog` options are kept, such as `-Xlog:gc*:file=gc.log`.
- printed settings: `-XshowSettings`, in any form (bare, or with `:all`, `:properties`, or `:system`). It prints the system properties, including the command line, to the game's output. The whole option is blocked, so `-XshowSettings:vm` is removed too.
- HTTP and TLS debug output: `-Djdk.httpclient.` (the HTTP client's logging, which prints request headers), `-Djdk.internal.httpclient.` (the JDK's internal HTTP client switches; their HTTP/1.1 output was checked and holds no token, but HTTP/2 header logging was not, so they are blocked as a precaution), and `-Djavax.net.debug` (TLS logging, which can print decrypted request headers)
- HTTP request capture: `-Dsun.net.http.captureRules`, which writes the bytes of plain HTTP requests to a file that the rules name. A probe with `HttpURLConnection` found the token in that file. The JDK does not capture HTTPS requests, but the option is blocked anyway, as a precaution.
- Java logging configuration: `-Djava.util.logging.*`. A logging file can turn on the JDK's `HttpURLConnection` logger, which prints each request's headers, including the `Authorization` header that carries the sign-in token. A probe with such a file printed the token to the output. The user names that file, so every `-Djava.util.logging.` option is blocked: the file, the class, the manager, and the handler levels.
- System logger level: `-Djdk.system.logger.*`. With `java.logging` removed from the module list (`--limit-modules` is kept, so this is possible), the JDK falls back to a console logger that reads `jdk.system.logger.level`, and at DEBUG it prints the same request headers, including the `Authorization` header. The launcher blocks the whole prefix for that reason.
- shared class archives, which the JVM loads from a path: `-XX:SharedArchiveFile`
- native library folders: `-Djava.library.path`, `-Djna.boot.library.path`, `-Djna.library.path`, `-Dorg.lwjgl.*`, `-Dsun.boot.*`
- the JVM compiler interface (JVMCI), which with native-library mode on loads a library from the folder that `-XX:JVMCILibPath` names: any option whose text contains `JVMCI` (for example `-XX:+EnableJVMCI` or `-XX:JVMCILibPath=…`), and `-Djdk.vm.ci.*` and `-Djdk.internal.vm.ci.*`
- all Fabric settings, including the mods folder, extra mods, and the game jar path: `-Dfabric.*`
- NeoForge settings that change which mods or code are loaded: `-Dfml.*`, `-Dbsl.*`, `-DlegacyClassPath*`,
  `-DignoreList`, `-DmergeModules`, and `-DlibraryDirectory`
- the Java home, trust store, and security settings: `-Djava.home`, `-Djavax.net.ssl.trustStore`, `-Djava.security.properties`, `-Djava.system.class.loader`
- code loaded from a URL or by name: RMI codebases (`-Djava.rmi.*`), JNDI lookups (`-Dcom.sun.jndi.*`), and log4j lookups and configuration (`-Dlog4j*`)
- Mojang's service hosts, which would send the sign-in token to another server: `-Dminecraft.api.*`
- remote management (JMX), which would open a network port: `-Dcom.sun.management.*`

The full list is in `launcher/src/main/kotlin/dev/lickity/launcher/config/AppConfig.kt`. This is a block
list, so an option that is not on it is passed to the game unchanged. The list covers the known ways the JVM can write
the sign-in token to a file or to the game's output, and the known ways it can send the token to another host. It is not
a complete list of JVM options. The JVM also reads options from environment variables, such as `JDK_JAVA_OPTIONS`,
`JAVA_TOOL_OPTIONS`, and `_JAVA_OPTIONS`, and the launcher does not filter those. Do not set them when you play.

## Caveats

- The G1 values above come from long-standing community tuning for Minecraft. Check them with
  spark's GC report on your own machine.
- Do not copy flags from random sources into the same launch. Conflicting GC options can
  prevent the JVM from starting.
- The Lickity launcher applies these flags automatically. It sets `-Xms` and `-Xmx` to the same
  value, taken from its memory setting. The defaults are in
  `launcher/src/main/kotlin/dev/lickity/launcher/config/AppConfig.kt`. The settings page has an
  "Extra JVM arguments" field. It starts with the launcher's defaults, and what you type replaces them, so copy any default
  you still want. An empty field uses the defaults.
