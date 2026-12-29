package com.Lilith.FMusic.fancy.events

import com.Lilith.FMusic.fancy.event.Event
import com.Lilith.FMusic.fancy.module.Module

abstract class ModuleToggleEvent(
    val module: Module,
) : Event {
    class Enable(module: Module) : ModuleToggleEvent(module)
    class Disable(module: Module) : ModuleToggleEvent(module)
}