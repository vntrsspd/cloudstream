package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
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
 * Browse popular titles by type, genre and region using TMDB, shown as a poster grid.
 * Tapping a poster calls [onPick] with the title so it can be searched in the installed extensions.
 */
object CategoriesDialog {
    private const val PREFS = "streambox_prefs"
    private const val KEY_TMDB = "tmdb_api_key"
    private const val API = "https://api.themoviedb.org/3"
    private const val IMAGE_BASE = "https://image.tmdb.org/t/p/w342"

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

    private class Item(val title: String, val posterUrl: String?)

    private class PosterAdapter(
        private val items: List<Item>,
        private val textColor: Int,
        private val onClick: (Item) -> Unit
    ) : RecyclerView.Adapter<PosterAdapter.Holder>() {

        class Holder(root: LinearLayout, val image: ImageView, val label: TextView) :
            RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val density = ctx.resources.displayMetrics.density
            val margin = (4 * density).toInt()

            val image = ImageView(ctx)
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.setBackgroundColor(0xFF2A2A2A.toInt())

            val label = TextView(ctx)
            label.textSize = 12f
            label.maxLines = 2
            label.ellipsize = TextUtils.TruncateAt.END
            label.setTextColor(textColor)
            label.setPadding(0, margin, 0, 0)

            val root = LinearLayout(ctx)
            root.orientation = LinearLayout.VERTICAL
            val params = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            params.setMargins(margin, margin, margin, margin)
            root.layoutParams = params
            root.addView(
                image,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (150 * density).toInt()
                )
            )
            root.addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            return Holder(root, image, label)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.label.text = item.title
            holder.image.loadImage(item.posterUrl)
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    fun show(context: Context, onPick: (String) -> Unit) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = prefs.getString(KEY_TMDB, null)?.trim()
        if (key.isNullOrEmpty()) {
            askForKey(context, prefs) { show(context, onPick) }
        } else {
            showBrowser(context, prefs, key, onPick)
        }
    }

    private fun themeTextColor(context: Context): Int {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(R.attr.textColor, value, true)) {
            if (value.resourceId != 0) context.getColor(value.resourceId) else value.data
        } else {
            Color.WHITE
        }
    }

    private fun askForKey(context: Context, prefs: SharedPreferences, onSaved: () -> Unit) {
        val density = context.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val input = EditText(context)
        input.hint = "TMDB API key"
        input.setSingleLine()
        val holder = LinearLayout(context)
        holder.setPadding(pad, 0, pad, 0)
        holder.addView(
            input,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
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
        val textColor = themeTextColor(context)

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
        status.setTextColor(textColor)
        status.setPadding(0, px(8), 0, px(4))

        val recycler = RecyclerView(context)
        recycler.layoutManager = GridLayoutManager(context, 3)

        val root = LinearLayout(context)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(px(16), px(8), px(16), 0)
        root.addView(typeSpinner)
        root.addView(genreSpinner)
        root.addView(regionSpinner)
        root.addView(status)
        root.addView(
            recycler,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(380))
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

        val items = ArrayList<Item>()
        val adapter = PosterAdapter(items, textColor) { item ->
            dialog.dismiss()
            onPick(item.title)
        }
        recycler.adapter = adapter

        var genreIds: List<Int?> = listOf(null)
        var request = 0
        var genreRequest = 0
        var page = 1
        var totalPages = 1
        var loading = false
        var baseUrl = ""
        var currentTv = false
        val errorText = "Could not load. Check your API key and internet connection."

        fun fetchPage(pageToLoad: Int) {
            val myRequest = request
            val tv = currentTv
            loading = true
            status.text = if (pageToLoad == 1) "Loading…" else "Loading more…"
            scope.launch {
                try {
                    val json = JSONObject(fetch("$baseUrl&page=$pageToLoad"))
                    if (myRequest != request) return@launch
                    val results = json.optJSONArray("results")
                    val start = items.size
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val entry = results.getJSONObject(i)
                            val name = entry.optString(if (tv) "name" else "title")
                            if (name.isEmpty()) continue
                            val poster = if (entry.isNull("poster_path")) {
                                null
                            } else {
                                IMAGE_BASE + entry.optString("poster_path")
                            }
                            items.add(Item(name, poster))
                        }
                    }
                    adapter.notifyItemRangeInserted(start, items.size - start)
                    page = pageToLoad
                    totalPages = minOf(json.optInt("total_pages", 1), 500)
                    status.text =
                        if (items.isEmpty()) "No results" else "Tap a poster to search for it"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (myRequest == request) status.text = errorText
                } finally {
                    if (myRequest == request) loading = false
                }
            }
        }

        fun loadResults() {
            request++
            currentTv = typeSpinner.selectedItemPosition == 1
            val genreId = genreIds.getOrNull(genreSpinner.selectedItemPosition)
            val region = regions.getOrNull(regionSpinner.selectedItemPosition)?.second.orEmpty()
            val kind = if (currentTv) "tv" else "movie"
            val url = StringBuilder(
                "$API/discover/$kind?api_key=$key&language=en-US" +
                        "&include_adult=false&sort_by=popularity.desc"
            )
            if (genreId != null) url.append("&with_genres=").append(genreId)
            if (region.isNotEmpty()) url.append("&with_origin_country=").append(region)
            baseUrl = url.toString()
            page = 1
            totalPages = 1
            val oldSize = items.size
            items.clear()
            adapter.notifyItemRangeRemoved(0, oldSize)
            fetchPage(1)
        }

        fun loadGenres() {
            genreRequest++
            val myRequest = genreRequest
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
                    if (myRequest != genreRequest) return@launch
                    genreIds = ids
                    genreSpinner.adapter = ArrayAdapter(
                        context,
                        android.R.layout.simple_spinner_dropdown_item,
                        names
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (myRequest == genreRequest) status.text = errorText
                }
            }
        }

        typeSpinner.onItemSelectedListener = listener { loadGenres() }
        genreSpinner.onItemSelectedListener = listener { loadResults() }
        regionSpinner.onItemSelectedListener = listener { loadResults() }

        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !loading && page < totalPages && !rv.canScrollVertically(1)) {
                    fetchPage(page + 1)
                }
            }
        })

        dialog.show()
    }
}
