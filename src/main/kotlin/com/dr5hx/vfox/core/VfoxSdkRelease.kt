package com.dr5hx.vfox.core

internal enum class JavaDistribution(val argument: String, val displayName: String, private val pluginName: String = argument) {
    OPENJDK("open", "OpenJDK", "openjdk"),
    ORACLE("oracle", "Oracle JDK"),
    BISHENG("bsg", "BiSheng JDK", "bisheng"),
    CORRETTO("amzn", "Amazon Corretto", "corretto"),
    DRAGONWELL("albba", "Alibaba Dragonwell", "dragonwell"),
    GRAALVM("graal", "Oracle GraalVM", "graalvm"),
    GRAALVM_COMMUNITY("graalce", "GraalVM Community Edition", "graalvm_community"),
    KONA("kona", "Tencent Kona"),
    LIBERICA("librca", "BellSoft Liberica JDK", "liberica"),
    LIBERICA_NATIVE("nik", "Liberica Native Image Kit", "liberica_native"),
    MANDREL("mandrel", "Mandrel"),
    MICROSOFT("ms", "Microsoft Build of OpenJDK", "microsoft"),
    SAP_MACHINE("sapmchn", "SapMachine", "sap_machine"),
    SEMERU("sem", "IBM Semeru Runtimes", "semeru"),
    TEMURIN("tem", "Eclipse Temurin", "temurin"),
    TRAVA("trava", "Trava OpenJDK"),
    ZULU("zulu", "Azul Zulu"),
    JETBRAINS("jb", "JetBrains Runtime", "jetbrains");

    fun manualVersion(text: String): String? {
        val input = text.trim()
        if (this == OPENJDK && input == "latest") return input
        val parts = input.split('-', limit = 2)
        fun isProvider(token: String) = token.equals(argument, true) || token.equals(pluginName, true)
        val version = when {
            parts.size == 1 -> input
            isProvider(parts[1]) -> parts[0]
            isProvider(parts[0]) -> parts[1]
            else -> return null
        }
        if (version.firstOrNull()?.isDigit() != true || '-' in version || !VfoxManagement.isVersion(version)) return null
        return if (this == OPENJDK) version else "$version-$argument"
    }
}

internal data class VfoxSdkRelease(
    val version: String,
    val note: String = "",
    val additions: String = "",
    val installed: Boolean = false,
) {
    val isLts: Boolean get() = lts.containsMatchIn(note.trimStart())

    companion object {
        private val lts = Regex("""^(?:(?:active|maintenance)\s+)?(?:LTS\b|long[- ]term support\b)""", RegexOption.IGNORE_CASE)
    }
}
