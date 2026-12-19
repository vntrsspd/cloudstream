package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Browse popular titles by type, genre and region using TMDB.
 * Tapping a title calls [onPick] with its name so it can be searched in the installed extensions.
 */
object CategoriesDialog {
    private const val PREFS = "streambox_prefs"
    private const val KEY_TMDB = "tmdb_api_key"
    private const val API = "https://api.themoviedb.org/3"

    private val regions = listOf(
        "All regions" to "",
        "United States" to "US",
        "South Korea" to "KR",
        "Japan" to "JP",
        "India" to "IN",
        "United Kingdom" to "GB",
        "France" to "FR",
        "Spain" to "ES",
        "Germany" to "DE",
        "China" to "CN",
        "Thailand" to "TH",
        "Philippines" to "PH",
        "Turkey" to "TR",
        "Italy" to "IT",
        "Mexico" to "MX",
        "Brazil" to "BR"
    )

    fun show(context: Context, onPick: (String) -> Unit) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = prefs.getString(KEY_TMDB, null)?.trim()
        if (key.isNullOrEmpty()) {
            askForKey(context, prefs) { show(context, onPick) }
        } else {
            showBrowser(context, prefs, key, onPick)
        }
    }

    private fun askForKey(context: Context, prefs: SharedPreferences, onSaved: () -> Unit) {
        val density = context.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val input = EditText(context).apply {
            hint = "TMDB API key"
            setSingleLine()
        }
        val holder = LinearLayout(context).apply {
            setPadding(pad, 0, pad, 0)
            addView(
                input,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        AlertDialog.Builder(context)
            .setTitle("TMDB API key")
            .setMessage("Paste your free TMDB API key (v3). It is stored only on this phone.")
            .setView(holder)
            .setPositiveButton("Save") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) {
                    prefs.edit().putString(KEY_TMDB, value).apply()
                    onSaved()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10000
        connection.readTimeout = 15000
        try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun listener(action: () -> Unit): AdapterView.OnItemSelectedListener {
        return object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                action()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun showBrowser(
        context: Context,
        prefs: SharedPreferences,
        key: String,
        onPick: (String) -> Unit
    ) {
        val density = context.resources.displayMetrics.density
        fun px(value: Int): Int = (value * density).toInt()

        val typeSpinner = Spinner(context)
        typeSpinner.adapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("Movies", "TV Shows")
        )
        val genreSpinner = Spinner(context)
        val regionSpinner = Spinner(context)
        regionSpinner.adapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_dropdown_item,
            regions.map { it.first }
        )
        val status = TextView(context)
        status.setPadding(0, px(8), 0, px(4))
        val listView = ListView(context)

        val root = LinearLayout(context)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(px(20), px(8), px(20), 0)
        root.addView(typeSpinner)
        root.addView(genreSpinner)
        root.addView(regionSpinner)
        root.addView(status)
        root.addView(
            listView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(320))
        )

        val dialog = AlertDialog.Builder(context)
            .setTitle("Categories")
            .setView(root)
            .setNegativeButton("Close", null)
            .setNeutralButton("Change key") { _, _ ->
                prefs.edit().remove(KEY_TMDB).apply()
                show(context, onPick)
            }
            .create()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        dialog.setOnDismissListener { scope.cancel() }

        var genreIds: List<Int?> = listOf(null)
        var titles: List<String> = emptyList()
        var request = 0
        val errorText = "Could not load. Check your API key and internet connection."

        fun loadResults() {
            val myRequest = ++request
            val tv = typeSpinner.selectedItemPosition == 1
            val genreId = genreIds.getOrNull(genreSpinner.selectedItemPosition)
            val region = regions.getOrNull(regionSpinner.selectedItemPosition)?.second.orEmpty()
            status.text = "Loading…"
            scope.launch {
                try {
                    val kind = if (tv) "tv" else "movie"
                    val url = StringBuilder(
                        "$API/discover/$kind?api_key=$key&language=en-US" +
                                "&include_adult=false&sort_by=popularity.desc&page=1"
                    )
                    if (genreId != null) url.append("&with_genres=").append(genreId)
                    if (region.isNotEmpty()) url.append("&with_origin_country=").append(region)

                    val results = JSONObject(fetch(url.toString())).optJSONArray("results")
                    val names = ArrayList<String>()
                    val labels = ArrayList<String>()
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val item = results.getJSONObject(i)
                            val name = item.optString(if (tv) "name" else "title")
                            if (name.isEmpty()) continue
                            val date = item.optString(if (tv) "first_air_date" else "release_date")
                            val year = if (date.length >= 4) " (" + date.substring(0, 4) + ")" else ""
                            names.add(name)
                            labels.add(name + year)
                        }
                    }
                    if (myRequest != request) return@launch
                    titles = names
                    listView.adapter =
                        ArrayAdapter(context, android.R.layout.simple_list_item_1, labels)
                    status.text =
                        if (labels.isEmpty()) "No results" else "Tap a title to search for it"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (myRequest == request) status.text = errorText
                }
            }
        }

        fun loadGenres() {
            val myRequest = ++request
            val tv = typeSpinner.selectedItemPosition == 1
            status.text = "Loading…"
            scope.launch {
                try {
                    val kind = if (tv) "tv" else "movie"
                    val genres = JSONObject(
                        fetch("$API/genre/$kind/list?api_key=$key&language=en-US")
                    ).optJSONArray("genres")
                    val ids = ArrayList<Int?>()
                    val names = ArrayList<String>()
                    ids.add(null)
                    names.add("All genres")
                    if (genres != null) {
                        for (i in 0 until genres.length()) {
                            val genre = genres.getJSONObject(i)
                            ids.add(genre.getInt("id"))
                            names.add(genre.getString("name"))
                        }
                    }
                    if (myRequest != request) return@launch
                    genreIds = ids
                    genreSpinner.adapter = ArrayAdapter(
                        context,
                        android.R.layout.simple_spinner_dropdown_item,
                        names
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (myRequest == request) status.text = errorText
                }
            }
        }

        typeSpinner.onItemSelectedListener = listener { loadGenres() }
        genreSpinner.onItemSelectedListener = listener { loadResults() }
        regionSpinner.onItemSelectedListener = listener { loadResults() }

        listView.setOnItemClickListener { _, _, position, _ ->
            val title = titles.getOrNull(position)
            if (title != null) {
                dialog.dismiss()
                onPick(title)
            }
        }

        dialog.show()
    }
}
