package com.mdmesh.core.config

import com.mdmesh.policy.organization.OrganizationControl
import com.mdmesh.policy.organization.OrganizationField
import com.mdmesh.proto.ConfigApplyPayload
import com.mdmesh.proto.ConfigOutcome

/**
 * Organization identity, lock-screen text, and support messages (`config.apply.organization`, protocol 1.14).
 *
 * Each sub-key (`name`, `lockScreenInfo`, `shortSupportMessage`, `longSupportMessage`) is managed independently:
 * omitting a previously managed sub-key — or omitting the whole `organization` section — clears ONLY the sub-keys
 * MDMesh previously managed, leaving unmanaged fields untouched.
 */
class OrganizationSection(
    private val control: OrganizationControl,
) : KeyedSection<String>("organization") {

    override fun entries(doc: ConfigApplyPayload): Map<String, String> {
        val org = doc.organization ?: return emptyMap()
        return buildMap {
            org.name?.takeIf { it.isNotBlank() }?.let { put(keyOf(OrganizationField.NAME), it) }
            org.lockScreenInfo?.takeIf { it.isNotBlank() }
                ?.let { put(keyOf(OrganizationField.LOCK_SCREEN_INFO), it) }
            org.shortSupportMessage?.takeIf { it.isNotBlank() }
                ?.let { put(keyOf(OrganizationField.SHORT_SUPPORT_MESSAGE), it) }
            org.longSupportMessage?.takeIf { it.isNotBlank() }
                ?.let { put(keyOf(OrganizationField.LONG_SUPPORT_MESSAGE), it) }
        }
    }

    override fun set(key: String, entry: String): String {
        val field = fieldOf(key) ?: return ConfigOutcome.UNSUPPORTED
        return toOutcome(control.apply(field, entry))
    }

    override fun release(key: String, entry: String?): String? {
        val field = fieldOf(key) ?: return null
        return toOutcome(control.release(field))
    }

    private fun keyOf(field: OrganizationField): String = "$name.${field.key}"

    private fun fieldOf(key: String): OrganizationField? =
        key.removePrefix("$name.").takeIf { it != key }?.let(OrganizationField::fromKey)
}
