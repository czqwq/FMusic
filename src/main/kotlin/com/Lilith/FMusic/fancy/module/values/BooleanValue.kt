package com.Lilith.FMusic.fancy.module.values

class BooleanValue(
    private var flag: Boolean,
) {
    fun get(): Boolean = flag
    fun set(flag: Boolean) {
        this.flag = flag
    }
    fun toggle() {
        set(!flag)
    }
}