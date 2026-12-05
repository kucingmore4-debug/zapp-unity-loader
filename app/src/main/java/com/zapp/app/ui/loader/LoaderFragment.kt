package com.zapp.app.ui.loader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.zapp.app.R
import com.zapp.app.loader.GameRuntime
import com.zapp.app.loader.UnityGameDetector
import com.zapp.app.loader.elfmod.ElfModMetadata
import com.zapp.app.loader.elfmod.ElfRefcountLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

// Loader section: grid of installed Unity games inside a border frame,
// library import/selection in the bottom bar. Tapping a game launches
// it directly through the hosted Unity runtime.
class LoaderFragment : Fragment() {

    private var games: List<UnityGameDetector.Game> = emptyList()
    private var libraries: List<ElfModMetadata> = emptyList()
    private var gridAdapter: GameAdapter? = null
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_loader, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyFrameMargins(view)
        val grid = view.findViewById<GridView>(R.id.loader_grid)
        gridAdapter = GameAdapter()
        grid.adapter = gridAdapter
        grid.setOnItemClickListener { _, _, position, _ ->
            val game = games.getOrNull(position) ?: return@setOnItemClickListener
            if (!game.supported) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.loader_unsupported, game.unsupportedReason),
                    Toast.LENGTH_LONG
                ).show()
                return@setOnItemClickListener
            }
            // Tap to launch: no separate launch button by design.
            prefs().edit().putString("selected_game_package", game.packageName).apply()
            applySelectedLibrary()
            startActivity(GameRuntime.launchIntent(requireContext()))
        }
        view.findViewById<View>(R.id.loader_import).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, IMPORT_REQUEST)
        }
        refreshLibraries(view)
        // Instant first paint from cache, then a background rescan.
        val cached = readCache()
        if (cached.isNotEmpty()) {
            showGames(view, cached)
        } else {
            view.findViewById<ProgressBar>(R.id.loader_progress).visibility = View.VISIBLE
            view.findViewById<TextView>(R.id.loader_status)
                .setText(R.string.loader_scanning)
        }
        rescan(view)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        gridAdapter = null
    }

    // Border frame: below the floating menu button (16dp margin + 48dp
    // button + breathing room), 5% margins left/right, 15% of the
    // screen height reserved at the bottom for the library bar.
    private fun applyFrameMargins(root: View) {
        root.post {
            val width = root.width
            val height = root.height
            if (width == 0 || height == 0) return@post
            val side = (width * 0.05f).toInt()
            val bottom = (height * 0.15f).toInt()
            val density = resources.displayMetrics.density
            val top = ((16 + 48 + 16) * density).toInt()
            val border = root.findViewById<View>(R.id.loader_border)
            (border.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = side
                rightMargin = side
                topMargin = top
                bottomMargin = bottom
            }
            border.requestLayout()
            val bar = root.findViewById<View>(R.id.loader_library_bar)
            (bar.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = side
                rightMargin = side
                bottomMargin = (height * 0.02f).toInt()
                this.height = bottom - (height * 0.04f).toInt()
            }
            bar.requestLayout()
        }
    }

    private fun prefs() =
        requireContext().getSharedPreferences("loader_configs", Context.MODE_PRIVATE)

    private fun cacheFile() = File(requireContext().filesDir, "loader_games_cache.json")

    private fun readCache(): List<UnityGameDetector.Game> {
        return try {
            val file = cacheFile()
            if (!file.isFile) return emptyList()
            val array = JSONArray(file.readText())
            val pm = requireContext().packageManager
            val out = ArrayList<UnityGameDetector.Game>()
            val seen = HashSet<String>()
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val pkg = o.getString("packageName")
                if (!seen.add(pkg)) continue // dedupe by package
                // Validate the cache entry against the installed
                // package: version, update time and APK path must
                // still match, or the entry is stale/mixed and the
                // background rescan will replace it.
                val info = try {
                    pm.getPackageInfo(pkg, 0)
                } catch (e: Exception) {
                    continue // uninstalled since the cache was written
                }
                val sourceDir = info.applicationInfo?.sourceDir
                val cachedSource = o.optString("sourceDir")
                val code = if (android.os.Build.VERSION.SDK_INT >= 28) {
                    info.getLongVersionCode()
                } else {
                    info.versionCode.toLong()
                }
                if (code != o.optLong("versionCode") ||
                    (o.optLong("lastUpdateTime") != 0L &&
                        info.lastUpdateTime != o.optLong("lastUpdateTime")) ||
                    sourceDir == null || !java.io.File(sourceDir).isFile ||
                    !UnityGameDetector.pathBelongsToPackage(sourceDir, pkg) ||
                    (cachedSource.isNotEmpty() && cachedSource != sourceDir)
                ) {
                    Log.w(TAG, "dropping stale cache entry for $pkg")
                    continue
                }
                val icon = try {
                    pm.getApplicationIcon(pkg)
                } catch (e: Exception) {
                    continue
                }
                out.add(
                    UnityGameDetector.Game(
                        pkg, o.optString("label", pkg), o.optString("versionName"),
                        o.optLong("versionCode"), icon, o.optInt("orientation"),
                        o.optBoolean("supported", true), o.optString("unsupportedReason"),
                        emptyList(), o.optString("evidence"),
                        info.lastUpdateTime, sourceDir
                    )
                )
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "game cache unreadable: $e")
            emptyList()
        }
    }

    private fun writeCache(list: List<UnityGameDetector.Game>) {
        try {
            val array = JSONArray()
            for (g in list) {
                array.put(
                    JSONObject()
                        .put("packageName", g.packageName)
                        .put("label", g.label)
                        .put("versionName", g.versionName)
                        .put("versionCode", g.versionCode)
                        .put("orientation", g.orientation)
                        .put("supported", g.supported)
                        .put("unsupportedReason", g.unsupportedReason)
                        .put("evidence", g.evidence)
                        .put("lastUpdateTime", g.lastUpdateTime)
                        .put("sourceDir", g.sourceDir)
                )
            }
            cacheFile().writeText(array.toString())
        } catch (e: Exception) {
            Log.w(TAG, "game cache write failed: $e")
        }
    }

    private fun rescan(view: View) {
        val appContext = requireContext().applicationContext
        executor.execute {
            val found = UnityGameDetector.detect(appContext)
            writeCache(found)
            activity?.runOnUiThread {
                if (isAdded) showGames(view, found)
            }
        }
    }

    private fun showGames(view: View, list: List<UnityGameDetector.Game>) {
        games = list
        view.findViewById<ProgressBar>(R.id.loader_progress).visibility = View.GONE
        view.findViewById<TextView>(R.id.loader_status).text =
            if (list.isEmpty()) getString(R.string.loader_no_games)
            else getString(R.string.loader_subtitle) + " • " + list.size
        gridAdapter?.notifyDataSetChanged()
    }

    private inner class GameAdapter : BaseAdapter() {
        override fun getCount() = games.size
        override fun getItem(position: Int) = games[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(
                R.layout.item_loader_game, parent, false
            )
            val game = games[position]
            view.findViewById<ImageView>(R.id.game_icon).setImageDrawable(game.icon)
            view.findViewById<TextView>(R.id.game_name).text = game.label
            view.alpha = if (game.supported) 1f else 0.45f
            return view
        }
    }

    // Libraries are mod .so files in files/mods. The dropdown selects
    // the single active library; enable/disable is the Canvas marker
    // file (<library>.so_invalid.txt next to the library).
    private fun modsDir(): File {
        val dir = File(requireContext().filesDir, "mods")
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    private fun refreshLibraries(view: View) {
        val files = modsDir().listFiles { f -> f.isFile && f.name.endsWith(".so") }
            ?.sortedBy { it.name } ?: emptyList()
        libraries = files.map { file ->
            try {
                ElfRefcountLoader.loadMetadata(file)
            } catch (e: Exception) {
                ElfModMetadata().apply {
                    modFile = file
                    name = file.name
                    displayName = file.name
                    modIsValid = false
                    invalidReason = e.message
                }
            }
        }
        val labels = ArrayList<String>()
        labels.add(getString(R.string.loader_no_library))
        for (lib in libraries) {
            labels.add(lib.displayName ?: lib.name)
        }
        val spinner = view.findViewById<Spinner>(R.id.loader_library_spinner)
        spinner.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, labels
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val selected = prefs().getString("selected_library", null)
        val index = libraries.indexOfFirst { it.name == selected }
        spinner.setSelection(if (index >= 0) index + 1 else 0)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, v: View?, position: Int, id: Long
            ) {
                val name = if (position == 0) null else libraries[position - 1].name
                prefs().edit().putString("selected_library", name).apply()
                applySelectedLibrary()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun applySelectedLibrary() {
        val selected = prefs().getString("selected_library", null)
        for (lib in libraries) {
            val file = lib.modFile ?: continue
            val marker = File(file.path + "_invalid.txt")
            try {
                if (lib.name == selected) marker.delete() else marker.createNewFile()
            } catch (e: Exception) {
                Log.w(TAG, "library marker update failed: $e")
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != IMPORT_REQUEST || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        val view = view ?: return
        val name = fileName(uri)
        if (name == null || !name.endsWith(".so")) {
            Toast.makeText(
                requireContext(), R.string.loader_import_not_so, Toast.LENGTH_LONG
            ).show()
            return
        }
        val tmp = File(requireContext().cacheDir, "import_tmp.so")
        try {
            val input = requireContext().contentResolver.openInputStream(uri)
                ?: throw java.io.IOException("Cannot open $uri")
            input.use { copy(it, FileOutputStream(tmp)) }
            // Validate metadata before installing; store under the
            // .config name so name == file name always holds.
            val meta = ElfRefcountLoader.loadMetadata(tmp)
            if (meta.name == null || !meta.name.endsWith(".so") ||
                meta.name.contains("/") || meta.name.contains("\\")
            ) {
                throw java.io.IOException("Invalid library name in .config: " + meta.name)
            }
            val dest = File(modsDir(), meta.name)
            if (dest.exists()) {
                throw java.io.IOException("Library already exists: " + meta.name)
            }
            FileInputStream(tmp).use { copy(it, FileOutputStream(dest)) }
            dest.setReadable(true)
            dest.setExecutable(true)
            prefs().edit().putString("selected_library", meta.name).apply()
            Toast.makeText(
                requireContext(),
                getString(R.string.loader_import_done, meta.name),
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Toast.makeText(
                requireContext(),
                getString(R.string.loader_import_failed, e.message),
                Toast.LENGTH_LONG
            ).show()
        } finally {
            tmp.delete()
        }
        refreshLibraries(view)
    }

    private fun copy(input: InputStream, output: OutputStream) {
        output.use { out ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                out.write(buf, 0, read)
            }
        }
    }

    private fun fileName(uri: Uri): String? {
        var cursor: Cursor? = null
        try {
            cursor = requireContext().contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0)
        } catch (e: Exception) {
            Log.w(TAG, "display name query failed: $e")
        } finally {
            cursor?.close()
        }
        val path = uri.lastPathSegment ?: return null
        return path.substring(path.lastIndexOf('/') + 1)
    }

    companion object {
        private const val TAG = "LoaderFragment"
        private const val IMPORT_REQUEST = 4101
    }
}
