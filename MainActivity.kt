package com.example.ereader

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: TextView
    private lateinit var bar: LinearLayout
    private lateinit var label: TextView
    private lateinit var prev: Button
    private lateinit var next: Button

    private var doc: PDDocument? = null
    private var uriKey = ""
    private var total = 0
    private var page = 0
    private var size = 18f
    private var dark = false
    private var pendingScroll = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        PDFBoxResourceLoader.init(applicationContext)
        prefs = getSharedPreferences("reader", MODE_PRIVATE)
        size = prefs.getFloat("size", 18f)
        dark = prefs.getBoolean("dark", false)
        buildUi()
        applyTheme()
        val saved = prefs.getString("uri", null)
        if (saved != null) openPdf(Uri.parse(saved)) else body.text = "Menu → Open PDF to choose a book."
    }

    private fun buildUi() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this)
        body = TextView(this).apply {
            setPadding(40, 32, 40, 32)
            setLineSpacing(0f, 1.3f)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        prev = Button(this).apply { text = "‹ Prev"; setOnClickListener { go(page - 1) } }
        next = Button(this).apply { text = "Next ›"; setOnClickListener { go(page + 1) } }
        label = TextView(this).apply { gravity = Gravity.CENTER; setOnClickListener { askPage() } }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(prev, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(next, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(root)
    }

    private fun applyTheme() {
        val bg = if (dark) Color.BLACK else Color.WHITE
        val fg = if (dark) Color.WHITE else Color.BLACK
        root.setBackgroundColor(bg); scroll.setBackgroundColor(bg); bar.setBackgroundColor(bg)
        body.setTextColor(fg); label.setTextColor(fg)
        for (btn in listOf(prev, next)) { btn.setBackgroundColor(if (dark) 0xFF333333.toInt() else 0xFFDDDDDD.toInt()); btn.setTextColor(fg) }
        window.statusBarColor = bg
        window.navigationBarColor = bg
        actionBar?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bg))
    }

    private fun applySize() {
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        prefs.edit().putFloat("size", size).apply()
    }

    // Volume keys: up = bigger, down = smaller
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { size = minOf(size + 2f, 48f); applySize(); true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { size = maxOf(size - 2f, 10f); applySize(); true }
            else -> super.onKeyDown(keyCode, event)
        }
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) true
        else super.onKeyUp(keyCode, event)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Open PDF"); menu.add(0, 2, 1, "Settings (theme)"); menu.add(0, 3, 2, "Go to page")
        return true
    }
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/pdf"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }, 100)
            2 -> AlertDialog.Builder(this).setTitle("Theme")
                .setSingleChoiceItems(arrayOf("Black text on white", "White text on black"), if (dark) 1 else 0) { d, w ->
                    dark = w == 1; prefs.edit().putBoolean("dark", dark).apply(); applyTheme(); d.dismiss()
                }.show()
            3 -> askPage()
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data ?: return
        if (req == 100 && res == RESULT_OK) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            prefs.edit().putString("uri", uri.toString()).apply()
            openPdf(uri)
        }
    }

    private fun openPdf(uri: Uri) {
        saveProgress()
        uriKey = uri.toString()
        body.text = "Loading…"
        thread {
            try {
                doc?.close()
                val d = contentResolver.openInputStream(uri)!!.use { PDDocument.load(it) }
                doc = d; total = d.numberOfPages
                page = prefs.getInt("page_$uriKey", 0).coerceIn(0, total - 1)
                pendingScroll = prefs.getInt("scroll_$uriKey", 0)
                runOnUiThread { showPage() }
            } catch (e: Exception) {
                runOnUiThread { body.text = "Couldn't open this PDF: ${e.message}" }
            }
        }
    }

    private fun showPage() {
        val d = doc ?: return
        label.text = "${page + 1} / $total"
        thread {
            val raw = try {
                PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(d)
            } catch (e: Exception) { "Error: ${e.message}" }
            // join hard line breaks inside paragraphs so text reflows
            val text = raw.trim().replace(Regex("(?<!\n)\n(?!\n)"), " ")
            runOnUiThread {
                body.text = if (text.isBlank()) "(No text on this page — it may be a scanned image.)" else text
                val y = pendingScroll; pendingScroll = 0
                scroll.post { scroll.scrollTo(0, y) }
            }
        }
    }

    private fun go(p: Int) {
        if (doc == null || p < 0 || p >= total) return
        page = p; pendingScroll = 0; saveProgress(); showPage()
    }

    private fun askPage() {
        if (doc == null) return
        val et = android.widget.EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        AlertDialog.Builder(this).setTitle("Go to page (1–$total)").setView(et)
            .setPositiveButton("Go") { _, _ ->
                et.text.toString().toIntOrNull()?.let { go(it - 1) } ?: Toast.makeText(this, "Invalid", Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun saveProgress() {
        if (uriKey.isEmpty() || doc == null) return
        prefs.edit().putInt("page_$uriKey", page).putInt("scroll_$uriKey", scroll.scrollY).apply()
    }

    override fun onPause() { saveProgress(); super.onPause() }
    override fun onDestroy() { doc?.close(); super.onDestroy() }
}
