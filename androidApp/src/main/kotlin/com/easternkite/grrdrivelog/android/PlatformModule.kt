package com.easternkite.grrdrivelog.android

import org.koin.core.module.Module
import org.koin.dsl.module

// WEFT_ALLOW_MANUAL_KOIN_DSL: Koin Annotations instantiate module classes themselves, so the process's
// already-created GrrApplication instance can only enter the graph through this one-definition DSL
// module; every definition that consumes it stays an annotated @Single factory.
/** Binds the process's [GrrApplication] instance so the annotated graph can inject it. */
public fun platformModule(app: GrrApplication): Module = module {
    single { app }
}
