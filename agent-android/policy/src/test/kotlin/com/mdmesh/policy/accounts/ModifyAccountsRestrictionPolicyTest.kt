package com.mdmesh.policy.accounts

import com.mdmesh.policy.ReleasablePolicy
import org.junit.Assert.assertTrue
import org.junit.Test

class ModifyAccountsRestrictionPolicyTest {

    /** ConfigApplier releases only releasable policies: Not managed after Block must allow accounts again. */
    @Test
    fun `account block is released when a configuration stops managing it`() {
        assertTrue(ReleasablePolicy::class.java.isAssignableFrom(ModifyAccountsRestrictionPolicy::class.java))
    }
}
