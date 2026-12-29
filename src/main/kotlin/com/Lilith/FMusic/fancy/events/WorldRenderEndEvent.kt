package com.Lilith.FMusic.fancy.events

import com.Lilith.FMusic.fancy.event.Event

data class WorldRenderEndEvent(
    val partialTicks: Float,
) : Event