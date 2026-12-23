package dev.lickity.launcher.modpack

import dev.lickity.launcher.pack.ModLoader
import dev.lickity.launcher.pack.PackManifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackSupportTests {
    private fun bundled(loader: ModLoader) =
        PackManifest("1.21.1", loader, if (loader == ModLoader.FABRIC) "0.20.1" else "21.1.268", emptyList())

    private fun check(minecraft: String, id: String?) = PackSupport.check(minecraft, id, ::bundled)

    private fun refusal(minecraft: String, id: String?): String = assertFailsWith<PackException> { check(minecraft, id) }.message

    @Test
    fun packsForTheInstalledOrAnEarlierLoaderVersionAreAccepted() {
        assertEquals(PackLoader(ModLoader.NEOFORGE, "21.1.268"), check("1.21.1", "neoforge-21.1.268"))
        // Compared as numbers: 9 is before 268, although "9" sorts after "268" as text.
        assertEquals(PackLoader(ModLoader.NEOFORGE, "21.1.9"), check("1.21.1", "neoforge-21.1.9"))
        assertEquals(PackLoader(ModLoader.FABRIC, "0.16.9"), check("1.21.1", "fabric-0.16.9"))
        assertEquals(PackLoader(ModLoader.FABRIC, "0.16.9"), check("1.21.1", "fabric-0.16.9-1.21.1"))
    }

    @Test
    fun packsThatNeedSomethingElseAreRefusedWithTheReason() {
        assertTrue("newer than the 21.1.268" in refusal("1.21.1", "neoforge-21.1.269"))
        assertTrue("21.0.10" in refusal("1.21.1", "neoforge-21.0.10"))
        assertTrue("newer" in refusal("1.21.1", "fabric-0.21.0"))
        assertTrue("Minecraft 1.20.1" in refusal("1.20.1", "neoforge-47.1.106"))
        assertTrue("forge-47.4.0" in refusal("1.20.1", "forge-47.4.0"))
        assertTrue("does not name a mod loader" in refusal("1.21.1", null))
        assertTrue("unknown" in refusal("1.21.1", "neoforge"))
        assertTrue("unknown" in refusal("1.21.1", "neoforge-latest"))
    }

    @Test
    fun theNeoForgeVersionThatAtm10NeedsIsTheOneLickityInstalls() {
        PackSupport.check("1.21.1", "neoforge-21.1.268")
    }

    @Test
    fun ordinaryPackPathsAreKept() {
        for (path in listOf("mods/L_Ender's Cataclysm 1.21.1-3.32.jar", "config/a/b.toml", "mods/[1.21.1] Mod (x)+y.jar", "kubejs/ünï.js")) {
            assertEquals(path, PackPaths.checked(path))
        }
        assertEquals("config/a.toml", PackPaths.checked("config\\a.toml"))
    }

    @Test
    fun pathsThatCouldLeaveTheFolderOrBreakOnWindowsAreRefused() {
        val unsafe = listOf(
            "", "/etc/x", "../x", "a/../../x", "a\\..\\..\\x", "C:/x", "C:x", "//server/x", "a//b", "./a", "a/", "a/.",
            "mods/x.jar:stream", "a/b.", "a/b ", "nul", "config/CON.txt", "a/com1.log", "a\u0000b", "a\nb", "a?b", "a*b",
            ".lickity-pack.json", "mods/.lickity-managed", ".LICKITY-running",
        )
        for (path in unsafe) assertNull(PackPaths.checked(path), "should be refused: $path")
    }
}
