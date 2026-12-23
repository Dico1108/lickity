package dev.lickity.launcher

import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.install.NeoForgeInstaller
import dev.lickity.launcher.mojang.Arguments
import dev.lickity.launcher.mojang.Rule
import dev.lickity.launcher.mojang.OsRule
import dev.lickity.launcher.mojang.Rules
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import dev.lickity.launcher.pack.ModLoader
import dev.lickity.launcher.pack.PackManifest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HashingTests {
    private fun tempFile(bytes: ByteArray) = Files.createTempFile("lickity-test", ".bin").also { Files.write(it, bytes) }

    @Test
    fun sha256OfKnownContent() {
        val file = tempFile("abc".toByteArray())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashing.hexOf(file, HashAlgo.SHA256),
        )
    }

    @Test
    fun sha1OfKnownContent() {
        val file = tempFile("abc".toByteArray())
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Hashing.hexOf(file, HashAlgo.SHA1))
    }

    @Test
    fun matchesIsCaseInsensitiveAndRejectsWrongDigest() {
        val file = tempFile("abc".toByteArray())
        val upper = ExpectedHash(HashAlgo.SHA1, "A9993E364706816ABA3E25717850C26C9CD0D89D")
        assertTrue(Hashing.matches(file, upper))
        val wrong = ExpectedHash(HashAlgo.SHA1, "0".repeat(40))
        assertFalse(Hashing.matches(file, wrong))
        assertFailsWith<IllegalStateException> { Hashing.requireMatch(file, wrong) }
    }

    @Test
    fun malformedDigestIsRejected() {
        assertFailsWith<IllegalArgumentException> { ExpectedHash(HashAlgo.SHA512, "abc") }
        assertFailsWith<IllegalArgumentException> { ExpectedHash(HashAlgo.SHA1, "z".repeat(40)) }
    }
}

class RulesTests {
    private val other = if (Rules.currentOs == "windows") "linux" else "windows"

    @Test
    fun noRulesAlwaysAllows() {
        assertTrue(Rules.allowed(null))
        assertTrue(Rules.allowed(emptyList()))
    }

    @Test
    fun osRuleMatchesCurrentPlatformOnly() {
        assertTrue(Rules.allowed(listOf(Rule("allow", OsRule(name = Rules.currentOs)))))
        assertFalse(Rules.allowed(listOf(Rule("allow", OsRule(name = other)))))
    }

    @Test
    fun disallowOverridesEarlierAllow() {
        val rules = listOf(
            Rule("allow"),
            Rule("disallow", OsRule(name = Rules.currentOs)),
        )
        assertFalse(Rules.allowed(rules))
    }

    @Test
    fun featureRequiringTrueNeverMatches() {
        // Lickity enables no optional features, so a rule that needs one never applies.
        assertFalse(Rules.allowed(listOf(Rule("allow", features = mapOf("is_demo_user" to true)))))
        assertTrue(Rules.allowed(listOf(Rule("allow", features = mapOf("is_demo_user" to false)))))
    }

    @Test
    fun placeholdersAreReplacedAndUnknownOnesBecomeEmpty() {
        val vars = mapOf("auth_player_name" to "Steve")
        assertEquals("--username Steve --x ", Rules.substitute("--username \${auth_player_name} --x \${missing}", vars))
    }

    @Test
    fun argumentsRespectRulesAndExpandArrays() {
        val json = Json { ignoreUnknownKeys = true }
        val entries: List<JsonElement> = json.parseToJsonElement(
            """
            [
              "--username", "${'$'}{auth_player_name}",
              {"rules":[{"action":"allow","features":{"is_demo_user":true}}],"value":"--demo"},
              {"rules":[{"action":"allow"}],"value":["--a","${'$'}{version_name}"]}
            ]
            """.trimIndent(),
        ).let { (it as kotlinx.serialization.json.JsonArray).toList() }

        val out = Rules.flattenArguments(entries, mapOf("auth_player_name" to "Alex", "version_name" to "v"))
        assertContentEquals(listOf("--username", "Alex", "--a", "v"), out)
    }

    @Test
    fun argumentsDataClassIsUsable() {
        assertTrue(Arguments().game.isEmpty())
    }
}

class InstallerTests {
    @Test
    fun mavenPathForPlainCoordinates() {
        assertEquals(
            "org/ow2/asm/asm/9.10.1/asm-9.10.1.jar",
            GameInstaller.mavenPath("org.ow2.asm:asm:9.10.1"),
        )
    }

    @Test
    fun mavenPathWithClassifier() {
        assertEquals(
            "org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3-natives-windows.jar",
            GameInstaller.mavenPath("org.lwjgl:lwjgl:3.3.3:natives-windows"),
        )
        assertEquals(
            "net/neoforged/neoform/1.0/neoform-1.0-mappings.txt",
            GameInstaller.mavenPath("net.neoforged:neoform:1.0:mappings@txt"),
        )
    }

    @Test
    fun uuidIsFormattedWithDashes() {
        assertEquals(
            "8f5b5f5a-1c2d-4e3f-9a0b-1c2d3e4f5a6b",
            MicrosoftAuth.formatUuid("8f5b5f5a1c2d4e3f9a0b1c2d3e4f5a6b"),
        )
    }
}

class PackManifestTests {
    @Test
    fun bundledPackManifestLoadsWithPinnedVersions() {
        val pack = PackManifest.load(ModLoader.FABRIC)
        assertEquals("1.21.1", pack.minecraft)
        assertEquals("0.20.1", pack.loaderVersion)
        assertTrue(pack.mods.isNotEmpty())
    }

    @Test
    fun theNeoForgePackHasTheSameModsExceptFabricApiAndPinnedInstallerHashes() {
        val neoForge = PackManifest.load(ModLoader.NEOFORGE)
        val fabric = PackManifest.load(ModLoader.FABRIC)
        assertEquals(fabric.minecraft, neoForge.minecraft)
        assertEquals(fabric.mods.map { it.id }.toSet() - "fabric-api", neoForge.mods.map { it.id }.toSet())
        assertTrue(neoForge.mods.filter { it.optional }.none { it.defaultOn })
        assertTrue(neoForge.loaderVersion in NeoForgeInstaller.PINS)
    }

    @Test
    fun everyModHasAModrinthUrlAndSha512() {
        for (mod in ModLoader.entries.flatMap { PackManifest.load(it).mods }) {
            assertTrue(mod.url.startsWith("https://cdn.modrinth.com/"), "bad url for ${mod.id}")
            assertEquals(128, mod.sha512.length, "bad sha512 for ${mod.id}")
        }
    }

    @Test
    fun optionalModsAreOffByDefaultAndFabricApiIsRequired() {
        val pack = PackManifest.load(ModLoader.FABRIC)
        val sodium = pack.mods.first { it.id == "sodium" }
        assertTrue(sodium.optional)
        assertFalse(sodium.defaultOn)
        val fabricApi = pack.mods.first { it.id == "fabric-api" }
        assertFalse(fabricApi.optional)
    }
}
