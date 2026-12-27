package com.mdmesh.siminventory.di

import com.mdmesh.core.telemetry.SimIccidCollector
import com.mdmesh.core.telemetry.SimInventorySource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class SimInventoryModule {
    @Binds
    abstract fun bindSimInventorySource(
        implementation: SimIccidCollector
    ): SimInventorySource
}
