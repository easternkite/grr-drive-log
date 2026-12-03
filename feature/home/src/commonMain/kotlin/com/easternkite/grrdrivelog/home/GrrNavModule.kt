package com.easternkite.grrdrivelog.home

import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Configuration
import org.koin.core.annotation.Module
import org.koin.core.annotation.Single
import run.thespot.weft.navigation.WeftNavController

/**
 * Scans this feature's Koin navigation entry and navigator definitions.
 *
 * The app module includes this module class (`@Module(includes = [GrrHomeModule::class])`), so the
 * app graph compiles the feature's entries and navigator in one pass instead of bridging them with a
 * hand-written module function.
 */
@Module
@ComponentScan
@Configuration
public class GrrHomeModule

/** Feature-owned navigator bound to Weft's shared navigation contract. */
@Single(binds = [WeftNavController::class])
public class GrrNavigator : WeftNavController()
