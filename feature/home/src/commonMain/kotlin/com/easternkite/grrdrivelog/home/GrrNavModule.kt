package com.easternkite.grrdrivelog.home

import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Configuration
import org.koin.core.annotation.Module
import org.koin.core.annotation.Single
import org.koin.core.module.Module as KoinModule
import run.thespot.weft.navigation.WeftNavController

/** Scans this feature's Koin navigation entry and navigator definitions. */
@Module
@ComponentScan
@Configuration
public class GrrHomeModule

/** Exposes the compiler-generated module to consumers in other Gradle modules. */
public fun grrHomeModule(): KoinModule = GrrHomeModule().module()

/** Feature-owned navigator bound to Weft's shared navigation contract. */
@Single(binds = [WeftNavController::class])
public class GrrNavigator : WeftNavController()
