package com.infinum.princeofversions

internal data class VersionWithBuild(
    val version: Version,
    // The digits of the build without leading zeros, empty for 0. Kept as text so a build of any length can be compared.
    val build: String,
)

internal object VersionParser {

    // Matches the part before the "-build" suffix: "1", "1.2", "1.2.3"
    private val regex = Regex("""^(\d+)(?:\.(\d+))?(?:\.(\d+))?$""")

    private const val MAJOR = 1
    private const val MINOR = 2
    private const val PATCH = 3

    /**
     * Parses version strings like "1", "1.2", "1.2.3" and "1.2.3-45".
     * Missing version segments default to 0, so "1-45" becomes "1.0.0-45".
     * A build that is not a whole number, like "1.0.1", "beta" or an empty one, counts as 0, same as in the
     * native iOS library. So an unusual build never makes the check fail.
     * Throws [IllegalArgumentException] if the version before the build is invalid.
     */
    fun parseWithBuild(raw: String): VersionWithBuild {
        val trimmed = raw.trim()
        val match = regex.matchEntire(trimmed.substringBefore('-'))
            ?: throw IllegalArgumentException("Invalid version string: '$raw'")

        fun groupInt(idx: Int): Int =
            match.groupValues.getOrNull(idx)
                ?.takeIf { it.isNotEmpty() }
                ?.toInt()
                ?: 0

        val major = groupInt(MAJOR)
        val minor = groupInt(MINOR)
        val patch = groupInt(PATCH)
        val build = trimmed.substringAfter('-', missingDelimiterValue = "")
            .takeIf { build -> build.all { it in '0'..'9' } }
            ?.trimStart('0')
            .orEmpty()

        return VersionWithBuild(
            version = Version(major, minor, patch),
            build = build,
        )
    }

    /**
     * Tolerant parser for "1", "1.2", "1.2.3" (ignores any "-build" suffix).
     */
    fun parseDots(raw: String): Version {
        val cleaned = raw.substringBefore('-')
        val parts = cleaned.split('.')

        fun partOrZero(idx: Int) =
            parts.getOrNull(idx)?.toIntOrNull() ?: 0

        return Version(
            major = partOrZero(0),
            minor = partOrZero(1),
            patch = partOrZero(2),
        )
    }
}
