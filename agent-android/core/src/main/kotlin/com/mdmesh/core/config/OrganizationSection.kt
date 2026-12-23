package com.mdmesh.core.config

import com.mdmesh.policy.OrganizationInfo
import com.mdmesh.proto.ConfigApplyPayload

/**
 * Organization name, support message and lock screen text (1.13), one outcome key per field
 * (`organization.<field>`). A field the document doesn't have is not managed: one an earlier document set is cleared,
 * and one nothing set is left as it is. The lock screen text is the one `device.lockscreenMessage` writes, so the
 * configuration's value replaces a command's message at the next apply.
 */
class OrganizationSection(private val organization: OrganizationInfo) : KeyedSection<String>(NAME) {
    override fun entries(doc: ConfigApplyPayload): Map<String, String> {
        val o = doc.organization ?: return emptyMap()
        return mapOf(
            key(OrganizationInfo.NAME) to o.name,
            key(OrganizationInfo.SUPPORT_MESSAGE) to o.supportMessage,
            key(OrganizationInfo.LOCK_SCREEN_INFO) to o.lockScreenInfo,
        ).mapNotNull { (key, value) -> value?.takeIf { it.isNotBlank() }?.let { key to it } }.toMap()
    }

    override fun set(key: String, entry: String): String = write(key, entry)

    override fun release(key: String, entry: String?): String? = write(key, null)

    private fun write(key: String, value: String?): String =
        toOutcome(organization.set(key.removePrefix("$NAME."), value))

    private fun key(field: String) = "$NAME.$field"

    companion object {
        const val NAME = "organization"
    }
}
