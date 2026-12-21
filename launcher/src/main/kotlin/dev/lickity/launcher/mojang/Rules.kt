package dev.lickity.launcher.mojang

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Evaluates Mojang "rules" blocks (OS and feature conditions) and expands argument templates.
 *
 * Lickity never enables optional features such as demo mode or custom resolution, so any rule
 * that requires a feature to be true does not match.
 */
object Rules {
    /** The Mojang OS name for this machine: "windows", "osx", or "linux". */
    val currentOs: String = run {
        val name = System.getProperty("os.name").lowercase(Locale.ROOT)
        when {
            name.contains("win") -> "windows"
            name.contains("mac") -> "osx"
            else -> "linux"
        }
    }

    /** True for 32-bit JVMs. Used by rules that restrict to "x86". */
    private val is32Bit: Boolean = System.getProperty("os.arch").let { it == "x86" || it == "i386" }

    /** Returns true if the rule list allows the entry. No rules means always allowed. */
    fun allowed(rules: List<Rule>?): Boolean {
        if (rules.isNullOrEmpty()) return true
        var allowed = false
        for (rule in rules) {
            if (matches(rule)) allowed = rule.action == "allow"
        }
        return allowed
    }

    internal fun matches(rule: Rule): Boolean {
        // Lickity enables no optional features, so a rule that requires any feature to be true never matches.
        if (rule.features != null && rule.features.any { (_, required) -> required }) return false
        val os = rule.os ?: return true
        if (os.name != null && os.name != currentOs) return false
        if (os.arch == "x86" && !is32Bit) return false
        return true
    }

    /**
     * Expands `${name}` placeholders. Unknown placeholders become empty strings, so a raw
     * `${...}` never reaches the game's command line.
     */
    fun substitute(template: String, vars: Map<String, String>): String =
        PLACEHOLDER.replace(template) { match -> vars[match.groupValues[1]] ?: "" }

    /**
     * Flattens a Mojang argument list (strings and rule-gated objects) into concrete strings.
     */
    fun flattenArguments(entries: List<JsonElement>, vars: Map<String, String>): List<String> {
        val out = mutableListOf<String>()
        for (entry in entries) {
            when (entry) {
                is JsonPrimitive -> out += substitute(entry.content, vars)
                is JsonObject -> {
                    val rules = entry["rules"]?.jsonArray?.map { ruleOf(it) }
                    if (!allowed(rules)) continue
                    when (val value = entry["value"]) {
                        is JsonPrimitive -> out += substitute(value.content, vars)
                        is JsonArray -> value.forEach { out += substitute(it.jsonPrimitive.content, vars) }
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }
        return out
    }

    private fun ruleOf(element: JsonElement): Rule {
        val obj = element.jsonObject
        val os = obj["os"]?.jsonObject?.let { o ->
            OsRule(
                name = o["name"]?.jsonPrimitive?.content,
                arch = o["arch"]?.jsonPrimitive?.content,
                version = o["version"]?.jsonPrimitive?.content,
            )
        }
        val features = obj["features"]?.jsonObject?.mapValues { (_, v) -> v.jsonPrimitive.content == "true" }
        return Rule(action = obj.getValue("action").jsonPrimitive.content, os = os, features = features)
    }

    private val PLACEHOLDER = Regex("""\$\{([A-Za-z0-9_]+)}""")
}
