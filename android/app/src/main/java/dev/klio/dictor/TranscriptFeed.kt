package dev.klio.dictor

internal data class TranscriptSnapshot(
    val confirmed: String = "",
    val draft: String = "",
    val hint: String = "Текст появится во время записи",
) {
    fun text(): String = (confirmed + draft).trim()
}

// Each recording has one producer. The activity can read its latest snapshot at any time.
internal class TranscriptFeed(hint: String = "Текст появится во время записи") {
    @Volatile var snapshot = TranscriptSnapshot(hint = hint)
        private set
    private var part: String? = null
    private var previousParts = ""

    fun update(part: String, confirmed: String?, draft: String) {
        val current = snapshot
        if (this.part != part) {
            this.part = part
            previousParts = current.confirmed
        }
        snapshot = current.copy(confirmed = confirmed?.let { previousParts + it } ?: current.confirmed, draft = draft)
    }

    fun hint(text: String) {
        snapshot = snapshot.copy(hint = text)
    }
}
