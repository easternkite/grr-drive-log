package com.easternkite.grrdrivelog.android

import org.koin.core.module.Module
import org.koin.dsl.module

/** Koin modules cannot take constructor arguments, so bind the Android Application through the DSL. */
public fun platformModule(app: GrrApplication): Module = module {
    single { app }
}
