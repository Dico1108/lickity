package dev.lickity.launcher

import dev.lickity.launcher.install.isUsableFabricProfile
import dev.lickity.launcher.mojang.FabricProfile
import dev.lickity.launcher.mojang.Library
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A Fabric profile is saved only when it can start the game for the version the pack names. */
class FabricProfileTests {
    private val loader = Library(name = "net.fabricmc:fabric-loader:0.20.1")

    private fun profile(
        inheritsFrom: String = "1.21.1",
        mainClass: String = "net.fabricmc.loader.impl.launch.knot.KnotClient",
        libraries: List<Library> = listOf(loader),
    ) = FabricProfile(
        id = "fabric-loader-0.20.1-1.21.1",
        inheritsFrom = inheritsFrom,
        mainClass = mainClass,
        libraries = libraries,
    )

    @Test
    fun aCompleteProfileForThisVersionIsUsable() {
        assertTrue(isUsableFabricProfile(profile(), "1.21.1"))
    }

    @Test
    fun aProfileForAnotherVersionIsNotUsable() {
        assertFalse(isUsableFabricProfile(profile(inheritsFrom = "1.20.4"), "1.21.1"))
    }

    @Test
    fun aProfileWithoutLibrariesIsNotUsable() {
        assertFalse(isUsableFabricProfile(profile(libraries = emptyList()), "1.21.1"))
    }

    @Test
    fun aProfileWithoutAMainClassIsNotUsable() {
        assertFalse(isUsableFabricProfile(profile(mainClass = " "), "1.21.1"))
    }
}
