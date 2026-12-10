package com.obdreader.app

/**
 * Fault-code meanings in a driver's words: maker-codes/plain-titles.tsv, one line per description the app can
 * give ([DtcDescriptions.Info.description], generic codes, cited maker tables and maker code lists alike) as
 * `mechanic's description<TAB>plain title`. tools/plain_check checks every description has one.
 *
 * The mechanic's description stays the reference: screens show the plain title first and the mechanic's
 * name under it, for the garage. A description with no plain title (a fallback such as "… this code isn't
 * in the app's list") is shown as it is.
 *
 * Pure (no Android). Safe to call from any thread. Read once, on first use.
 */
object PlainTitles {

    /** The file, as a Java resource (packed into the app with the maker code lists; see app/build.gradle.kts). */
    const val RESOURCE = "/maker-codes/plain-titles.tsv"

    /** Every plain title, by mechanic's description. */
    internal val all: Map<String, String> by lazy {
        PlainTitles::class.java.getResourceAsStream(RESOURCE)?.bufferedReader(Charsets.UTF_8)?.useLines { lines ->
            lines.mapNotNull { line ->
                line.split('\t').takeIf { it.size == 2 && it[1].isNotBlank() }?.let { it[0] to it[1].trim() }
            }.toMap()
        } ?: emptyMap()
    }

    /** [description] in a driver's words, or [description] itself when there's no plain title for it. */
    fun of(description: String): String = all[description] ?: description
}
