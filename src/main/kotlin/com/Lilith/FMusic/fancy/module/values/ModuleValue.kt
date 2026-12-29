package com.Lilith.FMusic.fancy.module.values

@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class ModuleValue(
    val name: String = "",
    val desc: String = ""
)