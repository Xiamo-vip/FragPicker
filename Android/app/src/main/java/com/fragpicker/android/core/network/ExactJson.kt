package com.fragpicker.android.core.network

/** Android JSONTokener rounds decimal literals through Double. Preserve their lexemes before parsing money. */
internal fun preserveJsonDecimals(raw: String): String {
    val out = StringBuilder(raw.length)
    var i = 0
    var quoted = false
    var escaped = false
    val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    while (i < raw.length) {
        val c = raw[i]
        if (quoted) {
            out.append(c)
            if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
            i++
        } else if (c == '"') { quoted = true; out.append(c); i++ }
        else if (c == '-' || c in '0'..'9') {
            val start = i
            while (i < raw.length && raw[i] !in ",}:] \t\r\n") i++
            val token = raw.substring(start, i)
            require(number.matches(token)) { "Invalid JSON number" }
            if (token.any { it == '.' || it == 'e' || it == 'E' }) out.append('"').append(token).append('"') else out.append(token)
        } else { out.append(c); i++ }
    }
    require(!quoted) { "Unterminated JSON string" }
    return out.toString()
}
