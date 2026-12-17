package com.allforu

import android.content.Context

/**
 * Local preferences for the AllPlay test build.
 *
 * The metadata key is kept on-device only.  Language and quality selections
 * are stored per Movies / Series / Anime section so the source engine can
 * rank adapters differently for each section later.
 */
object AllPlayPrefs {
    private const val PREFS = "allplay_prefs_v1"

    const val SECTION_MOVIES = "movies"
    const val SECTION_SERIES = "series"
    const val SECTION_ANIME = "anime"

    val sections = listOf(SECTION_MOVIES, SECTION_SERIES, SECTION_ANIME)

    val languages = listOf(
        "Tamil",
        "English",
        "Hindi",
        "Telugu",
        "Malayalam",
        "Kannada",
        "Spanish",
        "Japanese",
        "Korean",
        "Multi"
    )

    val qualities = listOf("Auto", "480p", "720p", "1080p", "4K")

    fun sectionLabel(section: String): String = when (section) {
        SECTION_MOVIES -> "Movies"
        SECTION_SERIES -> "Series"
        SECTION_ANIME -> "Anime"
        else -> section
    }

    fun tmdbKey(context: Context): String =
        prefs(context).getString("tmdb_key", "").orEmpty().trim()

    fun setTmdbKey(context: Context, key: String) {
        prefs(context).edit().putString("tmdb_key", key.trim()).apply()
    }

    fun languages(context: Context, section: String): LinkedHashSet<String> {
        val stored = prefs(context).getStringSet("langs_$section", null)
        val source = stored ?: defaultLanguages()
        return LinkedHashSet(languages.filter { source.contains(it) }.ifEmpty { defaultLanguages() })
    }

    fun setLanguages(context: Context, section: String, selected: Set<String>) {
        prefs(context).edit().putStringSet("langs_$section", selected.toHashSet()).apply()
    }

    fun quality(context: Context, section: String): String {
        val value = prefs(context).getString("quality_$section", null)
        return if (value != null && qualities.contains(value)) value else "Auto"
    }

    fun setQuality(context: Context, section: String, value: String) {
        prefs(context).edit().putString("quality_$section", value).apply()
    }

    fun defaultLanguages(): LinkedHashSet<String> = linkedSetOf("Tamil", "English")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
