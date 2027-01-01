package com.methos.pwndroid.ui

import com.methos.pwndroid.marauder.Mode

/**
 * The Pwnagotchi face set (from evilsocket/pwnagotchi, GPL-3.0) mapped to our
 * device Mode. Reproduced here to match the original look; keep this project's
 * license GPL-compatible.
 */
object Face {
    const val SLEEP = "(⇀‿‿↼)"
    const val SLEEP2 = "(≖‿‿≖)"
    const val AWAKE = "(◕‿‿◕)"
    const val BORED = "(-__-)"
    const val INTENSE = "(°▃▃°)"
    const val COOL = "(⌐■_■)"
    const val HAPPY = "(•‿‿•)"
    const val EXCITED = "(ᵔ◡◡ᵔ)"
    const val LOOK_R = "(☉_☉ )"
    const val LOOK_L = "( ☉_☉)"
    const val ANGRY = "(-_-')"
    const val BROKEN = "(☓‿‿☓)"
    const val FRIEND = "(♥‿‿♥)"

    /** Pick a face from mode + connection + a tick for simple animation. */
    fun of(mode: Mode, connected: Boolean, tick: Int): String = when {
        !connected -> if (tick % 2 == 0) SLEEP else SLEEP2
        mode == Mode.SCANNING -> if (tick % 2 == 0) LOOK_R else LOOK_L
        mode == Mode.SNIFFING -> INTENSE
        mode == Mode.ATTACKING -> COOL
        mode == Mode.ERROR -> BROKEN
        else -> if (tick % 4 == 0) HAPPY else AWAKE
    }

    /** The little status line the original shows under the face. */
    fun line(mode: Mode, connected: Boolean): String = when {
        !connected -> "ZzzZzz"
        mode == Mode.SCANNING -> "Hi! I'm looking around …"
        mode == Mode.SNIFFING -> "I'm listening for handshakes …"
        mode == Mode.ATTACKING -> "Let's play!"
        mode == Mode.ERROR -> "Something's wrong …"
        else -> "Hanging around …"
    }
}
