package com.mdmesh.core.telemetry

/**
 * Validates ICCIDs obtained from Android without converting them to numeric types.
 * No Luhn enforcement: operators can issue identifiers for which a strict check
 * would incorrectly reject a real SIM. Never log input values.
 */
internal object IccidSanitizer {
    private const val MIN_LENGTH = 18
    private const val MAX_LENGTH = 22

    fun validOrNull(raw: String?): String? =
        raw?.trim()?.takeIf {
            it.length in MIN_LENGTH..MAX_LENGTH &&
                it.all { digit -> digit in '0'..'9' }
        }

    fun unique(raw: Iterable<String?>): List<String> =
        raw.mapNotNull(::validOrNull).distinct()
}
