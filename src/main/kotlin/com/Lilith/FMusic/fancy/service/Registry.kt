package com.Lilith.FMusic.fancy.service

interface Registry<T> {
    fun register(item: T)
    fun unregister(item: T)
}