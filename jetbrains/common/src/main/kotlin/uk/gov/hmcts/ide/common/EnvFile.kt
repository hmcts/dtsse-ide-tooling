package uk.gov.hmcts.ide.common

/** Literal `KEY=VALUE` lines; blank lines, `#` comments and lines without a key are skipped. */
fun parseEnvFile(text: String): Map<String, String> {
    val values = LinkedHashMap<String, String>()
    for (raw in text.split(Regex("\r?\n"))) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val eq = line.indexOf('=')
        if (eq <= 0) continue
        values[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
    }
    return values
}
