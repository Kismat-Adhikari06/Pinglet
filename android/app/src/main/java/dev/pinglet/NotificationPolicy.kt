package dev.pinglet

/** Suppress progress updates such as outgoing message uploads. */
object NotificationPolicy {
    private val percent = Regex("""\s*\d{1,3}\s*%\s*""")
    fun isProgress(category: String?, max: Int, progress: Int, indeterminate: Boolean,
                   title: String, body: String): Boolean {
        if (category == "call") return false
        if (category == "progress" || max > 0 || progress > 0 || indeterminate) return true
        // Some apps render upload progress as text without a progress bar.
        return title.trim().startsWith("Message sending", ignoreCase = true) && percent.matches(body)
    }
}
