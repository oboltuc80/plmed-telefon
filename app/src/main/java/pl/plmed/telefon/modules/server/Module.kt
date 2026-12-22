package pl.plmed.telefon.modules.server

import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val serverModule = module {
    singleOf(::ServerService)
}
