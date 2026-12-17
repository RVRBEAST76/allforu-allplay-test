package com.allforu

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Full-screen AllPlay setup page.
 *
 * Movies / Series / Anime each keep separate language and quality choices.
 * The page is intentionally one persistent dialog opened from the plugin gear
 * or from the AllPlay settings card on Home.
 */
object AllPlaySettings {
    fun show(context: Context?) {
        val activity = activityOf(context) ?: run {
            context?.let {
                Toast.makeText(
                    it,
                    "Open CloudStream home once, then tap AllPlay Settings again",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        AllPlaySettingsScreen(activity).show()
    }

    private fun activityOf(context: Context?): Activity? {
        var current = context
        var guard = 0
        while (current != null && guard < 25) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
            guard++
        }
        return try {
            com.lagradost.cloudstream3.CommonActivity.activity
        } catch (_: Exception) {
            null
        }
    }
}

private class AllPlaySettingsScreen(private val act: Activity) {
    private val d = act.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private val C_BG = Color.rgb(6, 10, 22)
    private val C_BG2 = Color.rgb(12, 20, 42)
    private val C_CARD = Color.rgb(16, 25, 47)
    private val C_CARD2 = Color.rgb(24, 36, 64)
    private val C_TEXT = Color.rgb(245, 248, 255)
    private val C_SUB = Color.rgb(154, 168, 199)
    private val C_ACCENT = Color.rgb(87, 215, 255)
    private val C_ACCENT2 = Color.rgb(122, 132, 255)
    private val C_GOLD = Color.rgb(255, 209, 102)
    private val C_GREEN = Color.rgb(70, 224, 176)
    private val C_RED = Color.rgb(255, 107, 122)

    private var dialog: Dialog? = null
    private var closed = false
    private var selectedSection = AllPlayPrefs.SECTION_MOVIES

    private val selectedLangs = LinkedHashMap<String, LinkedHashSet<String>>()
    private val selectedQuality = LinkedHashMap<String, String>()

    private var keyInput: EditText? = null
    private var prefsBox: LinearLayout? = null
    private var statusText: TextView? = null
    private var testButton: TextView? = null
    private val tabViews = LinkedHashMap<String, TextView>()

    fun show() {
        for (section in AllPlayPrefs.sections) {
            selectedLangs[section] = AllPlayPrefs.languages(act, section)
            selectedQuality[section] = AllPlayPrefs.quality(act, section)
        }

        val root = buildRoot()
        val dlg = Dialog(act).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(root)
            setCanceledOnTouchOutside(false)
            setOnDismissListener {
                closed = true
            }
        }
        dialog = dlg
        dlg.show()
        dlg.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        renderPreferences()
    }

    private fun buildRoot(): View {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_BG, C_BG2)
            )
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }

        root.addView(header(), lpMatchWrap())
        root.addView(tabs(), lpMatchWrap().apply { topMargin = dp(12) })

        val scroll = ScrollView(act).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        content.addView(apiCard(), lpMatchWrap().apply { topMargin = dp(8) })
        content.addView(preferencesCard(), lpMatchWrap().apply { topMargin = dp(10) })
        content.addView(sourceCard(), lpMatchWrap().apply { topMargin = dp(10) })
        content.addView(infoCard(), lpMatchWrap().apply { topMargin = dp(10) })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(footer(), lpMatchWrap().apply { topMargin = dp(8) })
        return root
    }

    private fun header(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = label("▶", 22f, C_BG, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_ACCENT, C_ACCENT2)
            ).apply { cornerRadius = dp(13).toFloat() }
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(46), dp(46)))

        val titles = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("AllPlay", 21f, C_TEXT, true).apply {
            setPadding(dp(10), 0, 0, 0)
        })
        titles.addView(label("Movies · Series · Anime · Multi-language engine", 10.5f, C_SUB).apply {
            setPadding(dp(10), dp(2), 0, 0)
        })
        row.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val close = label("✕", 16f, C_SUB, true).apply {
            gravity = Gravity.CENTER
            background = rounded(C_CARD2, 12f)
            isClickable = true
            setOnClickListener { dialog?.dismiss() }
        }
        row.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)))
        return row
    }

    private fun tabs(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(C_CARD, 16f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        for (section in AllPlayPrefs.sections) {
            val tab = label(AllPlayPrefs.sectionLabel(section), 12.5f, C_SUB, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
                isClickable = true
                setOnClickListener {
                    selectedSection = section
                    updateTabs()
                    renderPreferences()
                }
            }
            tabViews[section] = tab
            row.addView(
                tab,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(2), 0, dp(2), 0)
                }
            )
        }
        updateTabs()
        return row
    }

    private fun updateTabs() {
        for ((section, view) in tabViews) {
            val active = section == selectedSection
            view.setTextColor(if (active) C_BG else C_SUB)
            view.background = if (active) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(C_ACCENT, C_ACCENT2)
                ).apply { cornerRadius = dp(12).toFloat() }
            } else {
                rounded(Color.TRANSPARENT, 12f)
            }
        }
    }

    private fun apiCard(): View {
        val card = card()
        card.addView(label("TMDB METADATA", 11f, C_ACCENT, true))
        card.addView(label("Paste a TMDB v3 API key or v4 Read Access Token. It unlocks the full Movies, Series and Anime database.", 11f, C_SUB).apply {
            setPadding(0, dp(4), 0, dp(8))
        })

        val input = EditText(act).apply {
            hint = "TMDB API key / Read Access Token"
            setHintTextColor(Color.rgb(105, 120, 152))
            setTextColor(C_TEXT)
            textSize = 13f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            background = rounded(C_BG, 12f, Color.rgb(41, 58, 95))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(AllPlayPrefs.tmdbKey(act))
        }
        keyInput = input
        card.addView(input, lpMatchWrap())

        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val test = button("TEST CONNECTION", C_ACCENT) { testConnection() }
        testButton = test
        row.addView(test, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
            topMargin = dp(8)
            marginEnd = dp(8)
        })
        val hint = label("Free key: themoviedb.org → Settings → API", 9.5f, C_SUB).apply {
            setPadding(dp(4), dp(8), 0, 0)
        }
        row.addView(hint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row, lpMatchWrap())
        return card
    }

    private fun preferencesCard(): View {
        val card = card()
        card.addView(label("PREFERENCES · ${AllPlayPrefs.sectionLabel(selectedSection).uppercase()}", 11f, C_ACCENT, true))
        card.addView(label("Used by the source engine to rank direct streams for this section.", 10.5f, C_SUB).apply {
            setPadding(0, dp(4), 0, dp(2))
        })
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        prefsBox = box
        card.addView(box, lpMatchWrap())
        return card
    }

    private fun renderPreferences() {
        val box = prefsBox ?: return
        box.removeAllViews()
        val section = selectedSection
        val selected = selectedLangs[section] ?: AllPlayPrefs.defaultLanguages().also {
            selectedLangs[section] = it
        }
        val quality = selectedQuality[section] ?: "Auto"

        box.addView(label("LANGUAGE / AUDIO", 10f, C_GOLD, true).apply {
            setPadding(0, dp(10), 0, dp(2))
        })
        box.addView(
            chipGrid(
                items = AllPlayPrefs.languages,
                columns = 3,
                isSelected = { selected.contains(it) },
                onClick = { lang ->
                    if (selected.contains(lang)) {
                        if (selected.size > 1) selected.remove(lang)
                    } else {
                        selected.add(lang)
                    }
                    renderPreferences()
                }
            ),
            lpMatchWrap()
        )

        box.addView(label("QUALITY", 10f, C_GOLD, true).apply {
            setPadding(0, dp(8), 0, dp(2))
        })
        box.addView(
            chipGrid(
                items = AllPlayPrefs.qualities,
                columns = 3,
                isSelected = { it == quality },
                onClick = { q ->
                    selectedQuality[section] = q
                    renderPreferences()
                }
            ),
            lpMatchWrap()
        )
    }

    private fun sourceCard(): View {
        val card = card()
        val count = AllPlayEngine.sources().size
        card.addView(label("SOURCE ENGINE", 11f, C_ACCENT, true))
        card.addView(label("Adapters active: $count", 12f, if (count > 0) C_GREEN else C_GOLD, true).apply {
            setPadding(0, dp(5), 0, dp(2))
        })
        card.addView(label("Test build: metadata + preferences only. Source adapters for Tamil, Spanish and other language sites will be registered here after the test repo is approved.", 10.5f, C_SUB).apply {
            setPadding(0, dp(2), 0, 0)
        })
        return card
    }

    private fun infoCard(): View {
        val card = card()
        card.addView(label("ENGINE FLOW", 11f, C_ACCENT, true))
        card.addView(label("1 · Pick a title from TMDB\n2 · Source adapters search their own site\n3 · Host resolver returns direct HLS / MP4\n4 · CloudStream player plays the selected language", 11f, C_SUB).apply {
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        return card
    }

    private fun footer(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val status = label("Ready", 10.5f, C_SUB).apply {
            maxLines = 2
        }
        statusText = status
        row.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val save = label("SAVE & APPLY", 12.5f, C_BG, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(C_GREEN, C_ACCENT)
            ).apply { cornerRadius = dp(14).toFloat() }
            isClickable = true
            setOnClickListener { saveAll() }
        }
        row.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }

    private fun saveAll() {
        val key = keyInput?.text?.toString().orEmpty().trim()
        AllPlayPrefs.setTmdbKey(act, key)
        for (section in AllPlayPrefs.sections) {
            AllPlayPrefs.setLanguages(
                act,
                section,
                selectedLangs[section] ?: AllPlayPrefs.defaultLanguages()
            )
            AllPlayPrefs.setQuality(act, section, selectedQuality[section] ?: "Auto")
        }
        setStatus(
            if (key.isBlank()) "Saved · add a TMDB key to load the catalogue" else "Saved ✓ Reopen AllPlay Home to refresh",
            if (key.isBlank()) C_GOLD else C_GREEN
        )
        Toast.makeText(act, "AllPlay settings saved", Toast.LENGTH_SHORT).show()
    }

    private fun testConnection() {
        val key = keyInput?.text?.toString().orEmpty().trim()
        if (key.isBlank()) {
            setStatus("Enter a TMDB API key first", C_RED)
            return
        }
        testButton?.isEnabled = false
        setStatus("Testing TMDB connection…", C_GOLD)
        Thread {
            val result = try {
                val bearer = key.startsWith("eyJ")
                val url = if (bearer) {
                    "https://api.themoviedb.org/3/configuration"
                } else {
                    "https://api.themoviedb.org/3/configuration?api_key=" +
                        URLEncoder.encode(key, "UTF-8")
                }
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 15000
                    setRequestProperty("Accept", "application/json")
                    if (bearer) setRequestProperty("Authorization", "Bearer $key")
                }
                val code = conn.responseCode
                conn.disconnect()
                code
            } catch (e: Exception) {
                -1
            }
            main.post {
                if (closed) return@post
                testButton?.isEnabled = true
                when {
                    result in 200..299 -> setStatus("TMDB connection OK ✓", C_GREEN)
                    result == 401 -> setStatus("TMDB rejected the key (401)", C_RED)
                    else -> setStatus("TMDB connection failed (${if (result > 0) result else "network"})", C_RED)
                }
            }
        }.start()
    }

    private fun setStatus(text: String, color: Int) {
        statusText?.text = text
        statusText?.setTextColor(color)
    }

    // --------------------------------------------------------------- builders

    private fun card(): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(C_CARD, 18f, Color.rgb(31, 46, 78))
        setPadding(dp(14), dp(13), dp(14), dp(13))
    }

    private fun chipGrid(
        items: List<String>,
        columns: Int,
        isSelected: (String) -> Boolean,
        onClick: (String) -> Unit
    ): View {
        val grid = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        var index = 0
        while (index < items.size) {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = columns.toFloat()
            }
            for (col in 0 until columns) {
                val item = items.getOrNull(index + col)
                if (item == null) {
                    row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
                    continue
                }
                val active = isSelected(item)
                val chip = label(item, 11.5f, if (active) C_BG else C_TEXT, active).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                    background = if (active) {
                        GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(C_ACCENT, C_ACCENT2)
                        ).apply { cornerRadius = dp(11).toFloat() }
                    } else {
                        rounded(C_CARD2, 11f, Color.rgb(44, 61, 98))
                    }
                    isClickable = true
                    setOnClickListener { onClick(item) }
                }
                row.addView(
                    chip,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                )
            }
            grid.addView(row, lpMatchWrap())
            index += columns
        }
        return grid
    }

    private fun button(text: String, color: Int, onClick: () -> Unit): TextView =
        label(text, 10.5f, color, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(C_CARD2, 11f, color)
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(act).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT_BOLD)
        }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(color)
            if (stroke != null) setStroke(dp(1f), stroke)
        }

    private fun lpMatchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun dp(value: Int): Int = (value * d + 0.5f).toInt()
    private fun dp(value: Float): Int = (value * d + 0.5f).toInt()
}
