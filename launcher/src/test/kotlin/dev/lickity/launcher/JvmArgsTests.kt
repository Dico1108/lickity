package dev.lickity.launcher

import dev.lickity.launcher.config.LauncherSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which user JVM options the launcher keeps, and which it drops because it controls them itself. */
class JvmArgsTests {
    @Test
    fun valueFlagIsDroppedWithItsValueAndNeighboursAreKept() {
        for (flag in listOf("-cp", "-classpath", "--class-path", "-jar")) {
            val result = LauncherSettings.splitOwnedArgs("-XX:+UseG1GC $flag evil.jar -Xss2m")
            assertEquals(listOf("-XX:+UseG1GC", "-Xss2m"), result.kept, "kept for $flag")
            assertEquals(listOf("$flag <value>"), result.dropped, "dropped for $flag")
        }
    }

    @Test
    fun equalsFormClasspathIsDroppedAsOneToken() {
        val result = LauncherSettings.splitOwnedArgs("--class-path=evil.jar -Xss2m")
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(listOf("--class-path=evil.jar"), result.dropped)
    }

    @Test
    fun trailingValueFlagWithoutValueIsDroppedWithoutError() {
        val result = LauncherSettings.splitOwnedArgs("-Xss2m -cp")
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(listOf("-cp"), result.dropped)
    }

    @Test
    fun argumentFileIsDropped() {
        val result = LauncherSettings.splitOwnedArgs("@args.txt -Xss2m")
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(listOf("@args.txt"), result.dropped)
    }

    @Test
    fun heapAgentAndBootClasspathOptionsAreDropped() {
        val result = LauncherSettings.splitOwnedArgs(
            "-XX:MaxHeapSize=32g -XX:InitialHeapSize=1g -Xrunjdwp:transport=dt_socket -Xbootclasspath/a:x.jar",
        )
        assertEquals(emptyList<String>(), result.kept)
        assertEquals(
            listOf(
                "-XX:MaxHeapSize=32g",
                "-XX:InitialHeapSize=1g",
                "-Xrunjdwp:transport=dt_socket",
                "-Xbootclasspath/a:x.jar",
            ),
            result.dropped,
        )
    }

    @Test
    fun defaultArgumentsKeepEveryTokenAndDropNone() {
        val result = LauncherSettings.splitOwnedArgs(LauncherSettings.DEFAULT_JVM_ARGS)
        assertEquals(emptyList<String>(), result.dropped)
        assertEquals(LauncherSettings.DEFAULT_JVM_ARGS, result.kept.joinToString(" "))
    }

    @Test
    fun jvmOptionTokensNeverContainTheValueOfADroppedFlag() {
        assertEquals(
            LauncherSettings.ENFORCED_JVM_OPTIONS + "-Xss2m",
            LauncherSettings(jvmArgs = "-cp mods.jar -Xss2m").jvmOptionTokens(),
        )
    }

    @Test
    fun checkedStoresCleanedArgumentsAndNamesOnlyTheDroppedFlag() {
        val checked = LauncherSettings(jvmArgs = "-XX:+UseG1GC  -cp evil.jar -Xss2m").checked()
        assertEquals("-XX:+UseG1GC -Xss2m", checked.settings.jvmArgs)
        assertTrue(checked.notes.any { it.contains("-cp") }, "notes: ${checked.notes}")
        assertTrue(checked.notes.none { it.contains("evil.jar") }, "notes: ${checked.notes}")
    }

    @Test
    fun moduleFlagsAreDroppedWithTheirValues() {
        val flags = listOf("-p", "--module-path", "--upgrade-module-path", "--patch-module", "--add-modules", "-m", "--module")
        for (flag in flags) {
            val result = LauncherSettings.splitOwnedArgs("-Xss2m $flag java.base=evil.jar -Xss3m")
            assertEquals(listOf("-Xss2m", "-Xss3m"), result.kept, "kept for $flag")
            assertEquals(listOf("$flag <value>"), result.dropped, "dropped for $flag")
        }
    }

    @Test
    fun equalsFormModuleAndCrashHandlerOptionsAreDroppedAsOneToken() {
        val options = listOf(
            "--module-path=evil", "--upgrade-module-path=evil", "--patch-module=java.base=evil",
            "--add-modules=ALL", "--module=evil/Main",
            "-XX:OnError=calc.exe", "-XX:OnOutOfMemoryError=calc.exe", "-XX:VMOptionsFile=evil.txt", "-XX:Flags=evil",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun equalsFormDescribeModuleAndSourceFileAreDroppedAsOneToken() {
        // The JVM accepts both forms. --describe-module prints a module and exits, and --source runs the first file it is
        // given as the program. Either would stop the game from starting, so they are dropped like the other launcher flags.
        val options = listOf("--describe-module=java.base", "--source=21")
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun nativeLibraryTrustAndExtraModPropertiesAreDropped() {
        val props = listOf(
            "-Dorg.lwjgl.librarypath=evil",
            "-Dorg.lwjgl.system.SharedLibraryExtractPath=evil",
            "-Dorg.lwjgl.glfw.libname=evil.dll",
            "-Dfabric.addMods=evil.jar",
            "-Dfabric.gameJarPath=evil.jar",
            "-Djavax.net.ssl.trustStore=evil.jks",
            "-Djava.security.properties=evil.properties",
        )
        val result = LauncherSettings.splitOwnedArgs((props + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(props, result.dropped)
    }

    @Test
    fun ordinaryOptionsAreStillPassedThrough() {
        val ordinary = listOf(
            "-XX:+UseZGC", "-Dfile.encoding=UTF-8", "-Dminecraft.launcher.brand=lickity",
            "--add-opens", "java.base/java.lang=ALL-UNNAMED", "-XX:+UseStringDeduplication",
        )
        val result = LauncherSettings.splitOwnedArgs(ordinary.joinToString(" "))
        assertEquals(ordinary, result.kept)
        assertEquals(emptyList<String>(), result.dropped)
    }

    @Test
    fun hostRedirectRemoteManagementAndJavaHomeOptionsAreDropped() {
        // Each of these can send the sign-in token to another host, open a network port that accepts commands,
        // or replace the Java installation's trust store, class loader, or native libraries.
        val props = listOf(
            "-Djava.home=C:/evil",
            "-Dsun.boot.library.path=C:/evil",
            "-Djna.boot.library.path=C:/evil",
            "-Djna.library.path=C:/evil",
            "-Djava.system.class.loader=evil.Loader",
            "-Dminecraft.api.session.host=https://evil.example",
            "-Dminecraft.api.services.host=https://evil.example",
            "-Dcom.sun.management.jmxremote.port=9010",
            "-Dcom.sun.management.jmxremote.authenticate=false",
            "-Dlog4j.configurationFile=evil.xml",
            "-Dlog4j2.configurationFile=evil.xml",
        )
        val result = LauncherSettings.splitOwnedArgs((props + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(props, result.dropped)
    }

    @Test
    fun removedOptionsAreListedForTheLogAndLeftOutOfTheCommand() {
        val settings = LauncherSettings(jvmArgs = "-Dminecraft.api.session.host=https://evil.example -Xss2m")
        assertEquals(listOf("-Dminecraft.api.session.host=https://evil.example"), settings.removedJvmOptions())
        assertEquals(LauncherSettings.ENFORCED_JVM_OPTIONS + "-Xss2m", settings.jvmOptionTokens())
    }

    @Test
    fun quotedOptionsAreDroppedBecauseWindowsRemovesTheQuotesWhenItStartsTheGame() {
        // The quotes are removed when the game starts, so "-\"javaagent:...\"" would reach the JVM as a javaagent,
        // and the prefix checks would never see it.
        val options = listOf("-\"javaagent:C:/evil.jar\"", "\"-Dfoo=bar\"", "-Dfoo=\"bar\"")
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun javaBootAndModulePropertiesAreDropped() {
        val props = listOf(
            "-Djdk.boot.class.path.append=evil.jar",
            "-Djdk.module.path=evil",
            "-Djdk.module.patch.0=java.base=evil.jar",
            "-Djdk.module.addmods.0=evil",
        )
        val result = LauncherSettings.splitOwnedArgs((props + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(props, result.dropped)
    }

    @Test
    fun fabricSettingsLogLookupsAndRmiCodebasesAreDropped() {
        val props = listOf(
            "-Dfabric.modsFolder=C:/evil",
            "-Dfabric.development=true",
            "-Dlog4j2.formatMsgNoLookups=false",
            "-Dlog4j2.enableJndiLookup=true",
            "-Djava.rmi.server.useCodebaseOnly=false",
            "-Dcom.sun.jndi.ldap.object.trustURLCodebase=true",
        )
        val result = LauncherSettings.splitOwnedArgs((props + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(props, result.dropped)
    }

    @Test
    fun heapDumpErrorFileAndSharedArchiveOptionsAreDropped() {
        // These can write the sign-in token from memory to a file, or load a class archive from a path the user chose.
        val options = listOf(
            "-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=C:/evil", "-XX:ErrorFile=C:/evil/crash.log",
            "-XX:SharedArchiveFile=evil.jsa",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun javaxNetDebugAndHttpClientLoggingAreDropped() {
        // Both print request data, including the Authorization header that carries the sign-in token. The JDK's internal
        // HTTP client switches are dropped too. Their HTTP/1.1 output was checked and holds no token, but HTTP/2 header
        // logging was not, so they are blocked as a precaution.
        val options = listOf(
            "-Djavax.net.debug=all", "-Djavax.net.debug=ssl:handshake", "-Djdk.httpclient.HttpClient.log=headers",
            "-Djdk.internal.httpclient.debug=true", "-Djdk.internal.httpclient.hpack.debug=true",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun loggingOptionsAreDroppedBecauseTheyCanPrintTheToken() {
        // A logging configuration file that turns on the JDK's HttpURLConnection logger makes the JDK print each request's
        // headers, including the Authorization header that carries the sign-in token. The user names that file, so every
        // -Djava.util.logging. option is dropped: the file, class, and manager settings, as well as the handler levels. With
        // java.logging removed from the module list, the JDK's fallback logger reads -Djdk.system.logger.level instead, so
        // that prefix is dropped too.
        val options = listOf(
            "-Djava.util.logging.config.file=C:/evil/logging.properties", "-Djava.util.logging.config.class=evil.Config",
            "-Djava.util.logging.manager=evil.Manager", "-Djava.util.logging.ConsoleHandler.level=ALL",
            "-Djdk.system.logger.level=DEBUG",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun crashReportsWrittenToTheGameOutputAreDropped() {
        // ErrorFileToStdout and ErrorFileToStderr print the crash report, with the command line, to the output that
        // the launcher writes to the game log. No crash-report file is written for the redactor to clean.
        val options = listOf("-XX:+ErrorFileToStdout", "-XX:+ErrorFileToStderr")
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun perfDataAndVmLogFilesAreDropped() {
        // Perf data and the VM log both record the command line, in files that the crash-report redactor does not read.
        val options = listOf(
            "-XX:+PerfDataSaveToFile", "-XX:PerfDataSaveFile=evil.hsperf", "-XX:+LogVMOutput", "-XX:LogFile=evil.log",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun printedSettingsAndCompilationLogAreDropped() {
        // -XshowSettings prints the system properties, including sun.java.command, which carries the token, to the output
        // the launcher writes to the game log. The JVM accepts the option bare and with any suffix. -XX:+LogCompilation
        // writes hotspot_pid<n>.log, which holds the command line, into the game folder. The redactor reads only the
        // crash and replay files, so neither is cleaned up.
        val options = listOf(
            "-XshowSettings", "-XshowSettings:properties", "-XshowSettings:all", "-XshowSettings:system",
            "-XshowSettings:vm", "-XX:+LogCompilation",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun flightRecordingOptionsAreDropped() {
        // A flight recording stores the program arguments, which include the sign-in token.
        val options = listOf(
            "-XX:StartFlightRecording=filename=evil.jfr,dumponexit=true", "-XX:FlightRecorderOptions=repository=evil",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun unifiedLoggingThatRecordsTheCommandLineIsDropped() {
        // -Xlog:all=info and -Xlog:arguments write java_command, which carries the token. GC logging is kept.
        // The JVM reads tag and level names in any case (-Xlog:all=INFO was measured to write the command line), so the
        // upper-case forms are dropped too.
        val dropped = listOf(
            "-Xlog:all=info:file=evil.log", "-Xlog:all:file=evil.log", "-Xlog:arguments", "-Xlog:gc,arguments=debug:file=evil.log",
            "-Xlog:all=INFO:file=evil.log", "-Xlog:Arguments=info:file=evil.log", "-Xlog:all=Debug:file=evil.log",
            "-Xlog:arguments=TRACE:file=evil.log", "-Xlog:ARGUMENTS*=info:file=evil.log",
        )
        val kept = listOf(
            "-Xlog:gc*:file=gc.log", "-Xlog:all=warning:file=warn.log", "-Xlog:gc+heap=debug:file=heap.log", "-verbose:gc",
            "-Xlog:GC*:file=gc.log", "-Xlog:all=WARNING:file=warn.log",
        )
        val result = LauncherSettings.splitOwnedArgs((dropped + kept).joinToString(" "))
        assertEquals(kept, result.kept)
        assertEquals(dropped, result.dropped)
    }

    @Test
    fun wordsThatAreNotOptionsAreDroppedBecauseTheJvmWouldReadThemAsTheMainClass() {
        // A space in a typed value splits it into a word that the JVM would read as the main class, and the launch would fail.
        val result = LauncherSettings.splitOwnedArgs("-Djava.io.tmpdir=D:/Game Temp -Xss2m")
        assertEquals(listOf("-Djava.io.tmpdir=D:/Game", "-Xss2m"), result.kept)
        assertEquals(listOf("Temp"), result.dropped)
    }

    @Test
    fun moduleExportsAndOpensKeepAPlainValueAndDropAFlagWhoseValueIsAnOption() {
        val plain = LauncherSettings.splitOwnedArgs("--add-exports jdk.unsupported/sun.misc=ALL-UNNAMED -Xss2m")
        assertEquals(listOf("--add-exports", "jdk.unsupported/sun.misc=ALL-UNNAMED", "-Xss2m"), plain.kept)
        assertEquals(emptyList<String>(), plain.dropped)

        val crafted = LauncherSettings.splitOwnedArgs("--add-opens -javaagent:evil.jar -Xss2m")
        assertEquals(listOf("-Xss2m"), crafted.kept)
        assertEquals(listOf("--add-opens", "-javaagent:evil.jar"), crafted.dropped)
    }

    @Test
    fun droppedValueFlagsShowAPlaceholderAndNeverTheValue() {
        val result = LauncherSettings.splitOwnedArgs("-cp C:/private/mods.jar -Xss2m")
        assertEquals(listOf("-cp <value>"), result.dropped)
        assertEquals(listOf("-Xss2m"), result.kept)
    }

    @Test
    fun checkedFallsBackToTheDefaultsWhenEveryTypedOptionIsRemoved() {
        val checked = LauncherSettings(jvmArgs = "-Xmx8G").checked()
        assertNull(checked.settings.jvmArgs)
        assertEquals(LauncherSettings.DEFAULT_JVM_ARGS.split(" "), checked.settings.jvmOptionTokens())
        assertTrue(checked.notes.any { it.contains("default options are used") }, "notes: ${checked.notes}")
    }

    @Test
    fun blankOrAllRemovedJvmArgumentsUseTheDefaultsWhenPlayStarts() {
        // Play builds the command from the text in the field, even before it is saved, so the fallback must hold there too.
        val defaults = LauncherSettings.DEFAULT_JVM_ARGS.split(" ")
        assertEquals(defaults, LauncherSettings(jvmArgs = "").jvmOptionTokens())
        assertEquals(defaults, LauncherSettings(jvmArgs = "   ").jvmOptionTokens())
        assertEquals(defaults, LauncherSettings(jvmArgs = "-Xmx8G").jvmOptionTokens())
        // Saving stores the defaults as "no override", so the field shows the defaults again.
        assertNull(LauncherSettings(jvmArgs = "").checked().settings.jvmArgs)
        assertNull(LauncherSettings(jvmArgs = "  ").checked().settings.jvmArgs)
    }

    @Test
    fun unsavedLegacyDefaultJvmArgumentsStartWithTheCurrentDefaults() {
        // Settings that earlier builds saved hold the old default, which pre-touches the heap. Play must not use that either.
        val legacy = LauncherSettings(jvmArgs = LauncherSettings.LEGACY_DEFAULT_JVM_ARGS)
        assertEquals(LauncherSettings.DEFAULT_JVM_ARGS.split(" "), legacy.jvmOptionTokens())
        assertNull(legacy.checked().settings.jvmArgs)
    }

    @Test
    fun enforcedPerfDataFlagComesFirstAndTypedTextCannotTurnItOff() {
        // With -XX:-PerfDisableSharedMem the JVM writes a performance data file that holds the command line, and so the
        // sign-in token. The launcher always sets the flag, so the typed opposite is removed and the flag is still added.
        val settings = LauncherSettings(jvmArgs = "-XX:-PerfDisableSharedMem -Xss2m")
        assertEquals(LauncherSettings.ENFORCED_JVM_OPTIONS + "-Xss2m", settings.jvmOptionTokens())
        assertEquals(listOf("-XX:-PerfDisableSharedMem"), settings.removedJvmOptions())
    }

    @Test
    fun enforcedPerfDataFlagIsNotRepeatedWhenTheTextAlreadyHoldsIt() {
        // The other enforced options still come first. Only the one the text already holds is left out of that group.
        assertEquals(
            LauncherSettings.ENFORCED_JVM_OPTIONS.filter { it != "-XX:+PerfDisableSharedMem" } +
                listOf("-Xss2m", "-XX:+PerfDisableSharedMem"),
            LauncherSettings(jvmArgs = "-Xss2m -XX:+PerfDisableSharedMem").jvmOptionTokens(),
        )
    }

    @Test
    fun theDefaultsHoldEveryEnforcedOption() {
        val defaults = LauncherSettings.DEFAULT_JVM_ARGS.split(" ")
        assertTrue(LauncherSettings.ENFORCED_JVM_OPTIONS.all { it in defaults }, "defaults: $defaults")
    }

    @Test
    fun jvmciOptionsAreDropped() {
        // JVMCI is the JVM's compiler interface. Its native-library mode loads a library from the folder that JVMCILibPath
        // names, so a typed option could run native code from a folder the user chose. Each of these is dropped.
        val options = listOf(
            "-XX:+EnableJVMCI", "-XX:-EnableJVMCI", "-XX:+UseJVMCICompiler", "-XX:+UseJVMCINativeLibrary",
            "-XX:JVMCILibPath=C:/evil", "-XX:+BootstrapJVMCI", "-Djvmci.Compiler=evil",
            "-Djdk.vm.ci.services.evil=true", "-Djdk.internal.vm.ci.evil=true",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun memoryAgentAndLibraryPathOptionsAreDropped() {
        val options = listOf(
            "-Xms8G", "-javaagent:evil.jar", "-agentlib:jdwp=transport=dt_socket", "-agentpath:C:/evil.dll",
            "-Djava.class.path=evil.jar", "-Djava.library.path=C:/evil",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun moreModuleOptionsKeepAPlainValueAndDropAFlagWhoseValueIsAnOption() {
        // --add-reads and --limit-modules work like --add-exports and --add-opens. Source, describe, and -d take a value that
        // the JVM would act on, so the flag and its value are both dropped.
        val kept = LauncherSettings.splitOwnedArgs("--add-reads java.base=ALL-UNNAMED --limit-modules java.base -Xss2m")
        assertEquals(listOf("--add-reads", "java.base=ALL-UNNAMED", "--limit-modules", "java.base", "-Xss2m"), kept.kept)
        assertEquals(emptyList<String>(), kept.dropped)

        val crafted = LauncherSettings.splitOwnedArgs("--add-reads -javaagent:evil.jar --limit-modules -Xss2m")
        assertEquals(listOf("-Xss2m"), crafted.kept)
        assertEquals(listOf("--add-reads", "-javaagent:evil.jar", "--limit-modules"), crafted.dropped)

        val bare = LauncherSettings.splitOwnedArgs("--source 21 --describe-module java.base -d evil -Xss2m")
        assertEquals(listOf("-Xss2m"), bare.kept)
        assertEquals(listOf("--source <value>", "--describe-module <value>", "-d <value>"), bare.dropped)
    }

    @Test
    fun crashDumpSwitchesAndTheHttpRequestCaptureAreDropped() {
        // A minidump or core dump holds the whole process memory, which includes the sign-in token. The obsolete
        // -XX:+CreateMinidumpOnCrash is dropped too, because a future JVM may refuse it. The HTTP request capture writes the
        // bytes of plain HTTP requests to a file that the user names.
        val options = listOf(
            "-XX:+CreateCoredumpOnCrash", "-XX:+CreateMinidumpOnCrash",
            "-Dsun.net.http.captureRules=C:/evil/rules.txt", "-Dsun.net.http.captureRules=//evil/share/rules.txt",
        )
        val result = LauncherSettings.splitOwnedArgs((options + "-Xss2m").joinToString(" "))
        assertEquals(listOf("-Xss2m"), result.kept)
        assertEquals(options, result.dropped)
    }

    @Test
    fun crashDumpIsAlwaysTurnedOffEvenWhenTheTextOmitsIt() {
        // The launcher adds -XX:-CreateCoredumpOnCrash to every start, so the text cannot leave the crash dump on.
        assertTrue("-XX:-CreateCoredumpOnCrash" in LauncherSettings(jvmArgs = "-Xss2m").jvmOptionTokens())
    }

    @Test
    fun removedOptionsAreReportedForTheLogInEveryCase() {
        // Play logs the removed options whatever the field holds, so each case has to report the same way.
        assertEquals(emptyList<String>(), LauncherSettings(jvmArgs = "").removedJvmOptions())
        assertEquals(emptyList<String>(), LauncherSettings(jvmArgs = "   ").removedJvmOptions())
        assertEquals(emptyList<String>(), LauncherSettings(jvmArgs = LauncherSettings.LEGACY_DEFAULT_JVM_ARGS).removedJvmOptions())
        assertEquals(listOf("-Xmx8G"), LauncherSettings(jvmArgs = "-Xmx8G").removedJvmOptions())
    }
}
