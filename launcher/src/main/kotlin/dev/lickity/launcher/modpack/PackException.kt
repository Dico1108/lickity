package dev.lickity.launcher.modpack

/** A modpack problem whose [message] is written for the player and can be shown in the window as it is. */
class PackException(override val message: String, cause: Throwable? = null) : Exception(message, cause)
