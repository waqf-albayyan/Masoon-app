package masoon.audio.catalog

/** The player accepts Quran reciters only. */
enum class Corpus(
    val code: String,
) {
    QURAN("quran"),
    ;

    companion object {
        fun fromCode(code: String): Corpus? = entries.firstOrNull { it.code == code }
    }
}
