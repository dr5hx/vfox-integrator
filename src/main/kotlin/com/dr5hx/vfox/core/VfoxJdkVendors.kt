package com.dr5hx.vfox.core

import java.io.File
import java.io.IOException

/**
 * Tells one JDK from another.
 *
 * A JDK's vendor is not in `vfox info --json`, but the java plugin names every release after the
 * distribution it came from: `21.0.7-graal`, `25.0.2+10-tem`, and no suffix at all for the OpenJDK
 * builds Foojay lists as `open`. The short names below are the ones the plugin's own
 * `lib/distribution_version.lua` maps to Foojay's distributions.
 *
 * A JavaFX build puts `-fx` after that distribution (`25.0.4+9-librca-fx`), so the suffix is
 * removed before the match; a release named in no way this table knows gets its answer from the JDK
 * itself, through [vendorFromRelease].
 */
private data class JdkDistribution(val suffix: String, val vendor: String)

/** The distribution a release with no suffix belongs to; the java plugin leaves it off OpenJDK. */
private const val OPENJDK = "OpenJDK"

/** The java plugin appends this for a JavaFX build, after the distribution: `25.0.4+9-librca-fx`. */
private const val JAVAFX = "-fx"

/**
 * Read shortest-first inside each family whose short names share a prefix — `graal` before
 * `graalce`, `sem` before `semcrt`, `adpt` before `adptj9` — so the longer, more specific name is
 * never mistaken for the shorter one.
 */
private val jdkDistributions = listOf(
    JdkDistribution("-graalce", "GraalVM CE"),
    JdkDistribution("-graal", "GraalVM"),
    JdkDistribution("-semcrt", "Semeru Certified"),
    JdkDistribution("-sem", "Semeru"),
    JdkDistribution("-adptj9", "AdoptOpenJDK J9"),
    JdkDistribution("-adpt", "AdoptOpenJDK"),
    JdkDistribution("-oracle", "Oracle"),
    JdkDistribution("-tem", "Temurin"),
    JdkDistribution("-zulu", "Zulu"),
    JdkDistribution("-librca", "Liberica"),
    JdkDistribution("-nik", "Liberica NIK"),
    JdkDistribution("-ms", "Microsoft"),
    JdkDistribution("-amzn", "Corretto"),
    JdkDistribution("-albba", "Dragonwell"),
    JdkDistribution("-bsg", "BiSheng"),
    JdkDistribution("-kona", "Kona"),
    JdkDistribution("-sapmchn", "SapMachine"),
    JdkDistribution("-mandrel", "Mandrel"),
    JdkDistribution("-jb", "JetBrains"),
    JdkDistribution("-trava", "Trava"),
    JdkDistribution("-eliya", "Eliya"),
    JdkDistribution("-opnlgc", "OpenLogic"),
    JdkDistribution("-rdht", "Red Hat"),
    JdkDistribution("-gln", "Gluon"),
    JdkDistribution("-loongnix_abi2", "Loongnix"),
    JdkDistribution("-loongnix_abi1", "Loongnix"),
)

/**
 * The vendor vfox's java plugin gives the release [version], or "" for a name whose suffix this
 * table does not know.
 *
 * A release with no suffix is an OpenJDK build, which is how the plugin writes Foojay's `open`
 * distribution; JavaFX builds carry `-fx` after the distribution and are read past it.
 */
internal fun jdkVendor(version: String): String {
    val release = version.removeSuffix(JAVAFX)
    if ('-' !in release) return OPENJDK
    return jdkDistributions.firstOrNull { release.endsWith(it.suffix) }?.vendor.orEmpty()
}

/**
 * The vendor a JDK names for itself in its `release` file, or null when it names none.
 *
 * This is the fallback for a release whose name the table above cannot read — a JDK vfox linked
 * under a name of its own, or a distribution the java plugin learned after this table was written.
 * Every GraalVM build records `IMPLEMENTOR="Oracle Corporation"` (Oracle's own included), so a
 * `GRAALVM_VERSION` field is what tells an Oracle GraalVM from a plain Oracle JDK.
 */
internal fun vendorFromRelease(home: File): String? {
    val text = try {
        File(home, "release").takeIf { it.isFile }?.readText()
    } catch (_: IOException) {
        null
    } ?: return null
    val fields = HashMap<String, String>()
    for (line in text.lineSequence()) {
        val key = line.substringBefore('=', "").trim()
        if (key.isEmpty()) continue
        fields[key] = line.substringAfter('=', "").trim().removeSurrounding("\"")
    }
    val implementor = fields["IMPLEMENTOR"] ?: fields["JAVA_VENDOR"] ?: return null
    if (implementor.isEmpty() || implementor.equals("N/A", ignoreCase = true)) return null
    val name = implementor.lowercase()
    if (!fields["GRAALVM_VERSION"].isNullOrBlank() || !fields["GRAALVM"].isNullOrBlank()) {
        return when {
            "community" in name -> "GraalVM CE"
            "bellsoft" in name -> "Liberica NIK"
            "red hat" in name -> "Mandrel"
            "gluon" in name -> "Gluon GraalVM"
            "oracle" in name -> "GraalVM"
            else -> "GraalVM"
        }
    }
    return when {
        "adoptium" in name -> "Temurin"
        "azul" in name -> "Zulu"
        "bellsoft" in name -> "Liberica"
        "amazon" in name -> "Corretto"
        "dragonwell" in name || "alibaba" in name -> "Dragonwell"
        "bisheng" in name || "huawei" in name -> "BiSheng"
        "konajdk" in name || "tencent" in name -> "Kona"
        "sap" in name -> "SapMachine"
        "semeru" in name || "international business machines" in name -> "Semeru"
        "jetbrains" in name -> "JetBrains"
        "microsoft" in name -> "Microsoft"
        "trava" in name -> "Trava"
        "oracle" in name -> "Oracle"
        "loongson" in name -> "Loongnix"
        else -> implementor
    }
}
