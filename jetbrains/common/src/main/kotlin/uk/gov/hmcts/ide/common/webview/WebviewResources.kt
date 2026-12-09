package uk.gov.hmcts.ide.common.webview

/** Read-only bundle of the assets a webview page loads. */
fun interface WebviewResources {
    /** Null when there is no such asset. [path] is relative to the bundle root and uses `/`. */
    fun read(path: String): ByteArray?

    companion object {
        /** Assets under [root] on the classpath, such as `/webview`, from the plugin jar. */
        fun fromClasspath(loader: ClassLoader, root: String): WebviewResources {
            val prefix = root.trim('/')
            return WebviewResources { path ->
                val clean = normalise(path) ?: return@WebviewResources null
                loader.getResourceAsStream("$prefix/$clean")?.use { it.readBytes() }
            }
        }

        /** Rejects paths that climb out of the root. */
        internal fun normalise(path: String): String? {
            val segments = path.trimStart('/').split('/')
            if (segments.any { it == ".." || it == "." || it.isEmpty() || it.contains('\\') }) return null
            return segments.joinToString("/")
        }

        fun mimeType(path: String): String =
            when (path.substringAfterLast('.', "").lowercase()) {
                "html" -> "text/html"
                "js", "mjs" -> "text/javascript"
                "css" -> "text/css"
                "json", "map" -> "application/json"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "gif" -> "image/gif"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "ttf" -> "font/ttf"
                "wasm" -> "application/wasm"
                "pdf" -> "application/pdf"
                else -> "application/octet-stream"
            }
    }
}
