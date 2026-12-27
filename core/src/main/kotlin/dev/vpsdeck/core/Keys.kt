package dev.vpsdeck.core

object Keys {
    const val ESC = "\u001b"
    val strip =
        listOf(
            "Esc" to ESC,
            "Ctrl" to "",
            "Alt" to "",
            "Tab" to "\t",
            "←" to ESC + "[D",
            "↑" to ESC + "[A",
            "↓" to ESC + "[B",
            "→" to ESC + "[C",
            "Ctrl+C" to "\u0003",
            "Ctrl+D" to "\u0004",
            "Ctrl+Z" to "\u001a",
            "Ctrl+L" to "\u000c",
            "Home" to ESC + "[H",
            "End" to ESC + "[F",
            "PgUp" to ESC + "[5~",
            "PgDn" to ESC + "[6~",
            "Del" to ESC + "[3~",
            "/" to "/",
            "|" to "|",
            "~" to "~",
            "-" to "-",
            ":" to ":",
            "_" to "_",
            "F1" to ESC + "OP",
            "F2" to ESC + "OQ",
            "F3" to ESC + "OR",
            "F4" to ESC + "OS",
            "F5" to ESC + "[15~",
            "F6" to ESC + "[17~",
            "F7" to ESC + "[18~",
            "F8" to ESC + "[19~",
            "F9" to ESC + "[20~",
            "F10" to ESC + "[21~",
            "F11" to ESC + "[23~",
            "F12" to ESC + "[24~",
        )

    fun modify(text: String, ctrl: Boolean, alt: Boolean): String {
        if (text.isEmpty()) return ""
        if (
            text.length == 3 &&
                text.startsWith(ESC + "[") &&
                text.last() in "ABCDHF" &&
                (ctrl || alt)
        ) {
            return ESC + "[1;" + (1 + (if (ctrl) 4 else 0) + (if (alt) 2 else 0)) + text.last()
        }
        val char = text.first().uppercaseChar()
        val value =
            if (ctrl && text.length == 1)
                when (char) {
                    ' ',
                    '2' -> "\u0000"
                    '?' -> "\u007f"
                    in '@'..'_' -> (char.code and 31).toChar().toString()
                    else -> text
                }
            else text
        return if (alt) ESC + value else value
    }
}
