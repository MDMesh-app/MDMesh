package com.mdmesh.policy.privatedns

import com.mdmesh.proto.ConfigPrivateDns
import java.util.Locale

/**
 * Pure JVM validator and canonicalizer for `config.apply.privateDns`.
 *
 * Matches `proto/vectors/private-dns.json`, `PrivateDnsPolicies.java` (server), and `privateDnsPolicy.ts` (console).
 */
object PrivateDnsValidator {

    const val MODE_OPPORTUNISTIC = "opportunistic"
    const val MODE_HOSTNAME = "hostname"
    const val MAX_HOST_LENGTH = 253
    const val MAX_LABEL_LENGTH = 63

    sealed class Result {
        data class Valid(
            val mode: String,
            val host: String?,
            val lock: Boolean,
        ) : Result()

        data object UnknownMode : Result()
        data class Invalid(val reason: String) : Result()
    }

    @Suppress("ReturnCount")
    fun validate(config: ConfigPrivateDns): Result {
        val lock = config.lock ?: false
        return when (config.mode) {
            MODE_OPPORTUNISTIC -> {
                if (config.host != null) {
                    Result.Invalid("host is forbidden when mode is opportunistic")
                } else {
                    Result.Valid(mode = MODE_OPPORTUNISTIC, host = null, lock = lock)
                }
            }
            MODE_HOSTNAME -> {
                val rawHost = config.host ?: return Result.Invalid("host is required when mode is hostname")
                val canonical = normalizeHostname(rawHost)
                    ?: return Result.Invalid("invalid Private DNS hostname")
                Result.Valid(mode = MODE_HOSTNAME, host = canonical, lock = lock)
            }
            else -> Result.UnknownMode
        }
    }

    /**
     * Validates and canonicalizes an ASCII FQDN using [Locale.ROOT]:
     * 1..253 chars, at least 2 labels, each label 1..63 chars `[a-z0-9-]` with no leading/trailing hyphen,
     * TLD containing at least one ASCII letter (rejecting IPv4 literals and all-numeric TLDs).
     */
    @Suppress("ReturnCount")
    fun normalizeHostname(raw: String?): String? {
        if (raw.isNullOrEmpty() || raw.length > MAX_HOST_LENGTH) return null
        // Validate strict ASCII before case folding so Unicode code points such as U+212A (Kelvin sign)
        // never fold into ASCII letters.
        if (!raw.all(::isAsciiHostChar)) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.first() == '.' || lower.last() == '.') return null
        val labels = lower.split('.')
        if (labels.size < 2) return null
        for (label in labels) {
            if (!isValidLabel(label)) return null
        }
        val tld = labels.last()
        if (tld.none { it in 'a'..'z' }) return null
        return lower
    }

    private fun isAsciiHostChar(c: Char): Boolean =
        isAsciiAlnum(c) || c == '-' || c == '.'

    private fun isAsciiAlnum(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    private fun isValidLabel(label: String): Boolean =
        label.length in 1..MAX_LABEL_LENGTH &&
            label.first() != '-' &&
            label.last() != '-' &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
}
