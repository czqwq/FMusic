package com.Lilith.FMusic.fancy.mc1710

/** Convert the active mouse backend's wheel events to the browser's 120 units per notch. */
internal object BrowserWheel {
    // Both GLFW and SDL lwjgl3ify accumulate fractions in totalScrollAmount
    // and expose whole notch counts through getEventDWheel(). Legacy LWJGL 2
    // already reports 120 units, including smaller high-resolution deltas.
    val notch: Int = try {
        Class.forName("org.lwjglx.input.Mouse", false, BrowserWheel::class.java.classLoader)
            .getField("totalScrollAmount")
        1
    } catch (_: ReflectiveOperationException) {
        120
    } catch (_: LinkageError) {
        120
    }

    // A combined SDL event can itself contain 120 notches. Only the backend
    // determines the units, never the magnitude of the current event.
    fun normalize(delta: Int): Int = delta * (120 / notch)
}
