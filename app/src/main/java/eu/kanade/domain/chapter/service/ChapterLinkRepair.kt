package eu.kanade.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter

/**
 * Matches chapter links the fork stores (pins, custom order, hidden chapters) to an entry's current
 * chapters after the source changed its chapter links, e.g. after an extension update. The chapter
 * list then drops the old chapters and adds them back under new links, so anything keyed by an old
 * link would silently stop applying.
 */
object ChapterLinkRepair {

    /**
     * Maps each of [storedUrls] that no current chapter uses to the URL of the current chapter it
     * belongs to. [moved] (old URL -> new URL) comes from the chapter sync, which pairs removed and
     * added chapters by chapter number. Anything else is matched by the chapter number found in the
     * old link, but only when exactly one current chapter has that number. Unmatched links are left out.
     */
    fun match(
        storedUrls: Collection<String>,
        current: List<Chapter>,
        moved: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val currentUrls = current.mapTo(HashSet()) { it.url }
        val byNumber = current.filter { it.isRecognizedNumber }.groupBy { it.chapterNumber }
        return storedUrls.asSequence()
            .filter { it !in currentUrls }
            .mapNotNull { old ->
                val new = moved[old]?.takeIf { it in currentUrls }
                    ?: numberIn(old)?.let { number -> byNumber[number]?.singleOrNull()?.url }
                new?.let { old to it }
            }
            .toMap()
    }

    // "chapter/12", "chapter-12-5", "ch_7", "episode.3"; the keyword must not be the end of a longer word
    private val chapterNumberRegex = Regex("""(?i)(?<![a-z])(?:chapter|chap|ch|episode)[-_/.]*(\d+(?:[.\-_]\d+)?)""")

    /** The chapter number in a chapter link, or null if the link doesn't clearly contain one. */
    fun numberIn(url: String): Double? {
        val raw = chapterNumberRegex.findAll(url).lastOrNull()?.groupValues?.get(1) ?: return null
        return raw.replace('-', '.').replace('_', '.').toDoubleOrNull()
    }
}
