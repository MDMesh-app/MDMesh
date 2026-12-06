package com.mdmesh.policy.accounts

import com.mdmesh.policy.PolicyOutcome
import com.mdmesh.policy.TogglePolicy

/**
 * Capability-abstracted control over adding and removing accounts (Settings > Accounts, and an app's own
 * "add account" flow, Google sign-in in the Play Store included).
 *
 * Polarity follows [TogglePolicy] and the `config.apply` contract (`true = allowed`): `setEnabled(false)` blocks
 * account changes, `setEnabled(true)` lifts the block. Accounts already on the device stay; the block only stops
 * new ones and the removal of existing ones. As Android documents for `DISALLOW_MODIFY_ACCOUNTS`, an installed
 * authenticator can still add accounts itself (`AccountManager.addAccountExplicitly`).
 *
 * Selected by [ModifyAccountsPolicyFactory].
 */
interface ModifyAccountsPolicy : TogglePolicy {

    override fun setEnabled(enabled: Boolean): PolicyOutcome

    companion object {
        const val CAPABILITY_KEY = "modifyAccounts"
    }
}
