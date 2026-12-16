package com.example.qwenchat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

private const val BASE = "https://chat.qwen.ai"
private const val REQ_FILE = 101
private const val MAX_ATT = 25 * 1024 * 1024

private val MODELS = listOf(
    "qwen3-235b-a22b",
    "qwen3-235b-a22b-thinking-2507",
    "qwen3-32b",
    "qwen3-32b-thinking",
    "qwen3-vl-plus",
    "qwen-vl-max",
    "qwen-vl-plus",
    "qwen-max",
    "qwen-plus",
    "qwen-turbo"
)

private enum class Mode(val label: String) {
    FAST("⚡ Быстро"),
    AUTO("🧠 Авто"),
    DEEP("🔮 Глубоко")
}

private data class Msg(
    var role: String,
    var content: String,
    var reasoning: String = "",
    var attName: String? = null,
    var attType: String? = null,
    var attUrl: String? = null,
    var attId: String? = null
)

private data class Chat(
    val id: String,
    var remote: String?,
    var title: String,
    var model: String,
    var mode: Mode,
    val created: Long,
    val msgs: MutableList<Msg>
)

private data class Att(val bytes: ByteArray, val name: String, val mime: String)

private val BG = 0xFF212121.toInt()
private val SURFACE = 0xFF2F2F2F.toInt()
private val SIDEBAR = 0xFF171717.toInt()
private val TEXT = 0xFFECECEC.toInt()
private val MUTED = 0xFF9B9B9B.toInt()
private val ACCENT = 0xFF10A37F.toInt()

class MainActivity : Activity() {
    private val client = OkHttpClient()
    private val io = Executors.newSingleThreadExecutor()
    private val chats = mutableListOf<Chat>()
    private lateinit var current: Chat
    private var pending: Att? = null

    private lateinit var chatBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: TextView
    private lateinit var modelBtn: TextView
    private lateinit var modeBtn: TextView
    private lateinit var previewRow: LinearLayout
    private lateinit var previewImg: ImageView
    private lateinit var previewName: TextView
    private lateinit var scrim: View
    private lateinit var drawer: LinearLayout
    private lateinit var historyBox: LinearLayout
    private var drawerW = 0

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val prefs by lazy { getSharedPreferences("qwen", MODE_PRIVATE) }
    private val chatsFile by lazy { File(filesDir, "chats.json") }

    private var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) { prefs.edit().putString("token", v).apply() }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        loadChats()
        build()
        refreshHeader()
        render()
        if (token.isEmpty()) showTokenDialog()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(color: Int, r: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun loadChats() {
        val raw = if (chatsFile.exists()) chatsFile.readText() else null
        if (!raw.isNullOrEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val c = Chat(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        remote = if (o.isNull("remote")) null else o.optString("remote"),
                        title = o.optString("title", "Новый чат"),
                        model = o.optString("model", MODELS[0]),
                        mode = try { Mode.valueOf(o.optString("mode", "AUTO")) } catch (e: Exception) { Mode.AUTO },
                        created = o.optLong("created", System.currentTimeMillis()),
                        msgs = mutableListOf()
                    )
                    val mArr = o.optJSONArray("msgs")
                    if (mArr != null) for (j in 0 until mArr.length()) {
                        val m = mArr.getJSONObject(j)
                        c.msgs.add(Msg(
                            role = m.optString("role", "user"),
                            content = m.optString("content", ""),
                            reasoning = m.optString("reasoning", ""),
                            attName = if (m.isNull("attName")) null else m.optString("attName"),
                            attType = if (m.isNull("attType")) null else m.optString("attType"),
                            attUrl = if (m.isNull("attUrl")) null else m.optString("attUrl"),
                            attId = if (m.isNull("attId")) null else m.optString("attId")
                        ))
                    }
                    chats.add(c)
                }
            } catch (e: Exception) { Log.e("Qwen", "load", e) }
        }
        if (chats.isEmpty()) {
            current = Chat(UUID.randomUUID().toString(), null, "Новый чат", MODELS[0], Mode.AUTO, System.currentTimeMillis(), mutableListOf())
            chats.add(current)
        } else {
            val activeId = prefs.getString("active_id", null)
            current = chats.find { it.id == activeId } ?: chats.first()
        }
    }

    private fun saveChats() {
        try {
            val arr = JSONArray()
            for (c in chats) {
                val o = JSONObject()
                o.put("id", c.id)
                o.put("remote", c.remote ?: JSONObject.NULL)
                o.put("title", c.title)
                o.put("model", c.model)
                o.put("mode", c.mode.name)
                o.put("created", c.created)
                val mArr = JSONArray()
                for (m in c.msgs) {
                    val mo = JSONObject()
                    mo.put("role", m.role)
                    mo.put("content", m.content)
                    if (m.reasoning.isNotEmpty()) mo.put("reasoning", m.reasoning)
                    if (m.attName != null) mo.put("attName", m.attName)
                    if (m.attType != null) mo.put("attType", m.attType)
                    if (m.attUrl != null) mo.put("attUrl", m.attUrl)
                    if (m.attId != null) mo.put("attId", m.attId)
                    mArr.put(mo)
                }
                o.put("msgs", mArr)
                arr.put(o)
            }
            chatsFile.writeText(arr.toString())
            prefs.edit().putString("active_id", current.id).apply()
        } catch (e: Exception) { Log.e("Qwen", "save", e) }
    }

    private fun effModel(c: Chat): String {
        if (c.mode != Mode.DEEP || c.model.contains("thinking")) return c.model
        return when (c.model) {
            "qwen3-235b-a22b" -> "qwen3-235b-a22b-thinking-2507"
            "qwen3-32b" -> "qwen3-32b-thinking"
            else -> c.model
        }
    }

    private fun refreshHeader() {
        modelBtn.text = current.model + " ▾"
        modeBtn.text = current.mode.label
    }

    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(8), dp(6))
        }
        header.addView(TextView(this).apply {
            text = "☰"; textSize = 22f; setTextColor(TEXT); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { openDrawer() }
        })
        modelBtn = TextView(this).apply {
            textSize = 14f; setTextColor(TEXT)
            background = box(SURFACE, 18)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(4); marginEnd = dp(6) }
            setOnClickListener { pickModel() }
        }
        header.addView(modelBtn)
        modeBtn = TextView(this).apply {
            textSize = 12f; setTextColor(TEXT)
            background = box(SURFACE, 18)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(4) }
            setOnClickListener { pickMode() }
        }
        header.addView(modeBtn)
        header.addView(TextView(this).apply {
            text = "+"; textSize = 26f; setTextColor(TEXT); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { newChat() }
        })

        scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            isFillViewport = true
        }
        chatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        scroll.addView(chatBox, LinearLayout.LayoutParams(MATCH, WRAP))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(10))
        }
        previewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = box(SURFACE, 16)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) }
        }
        previewImg = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) }
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        previewName = TextView(this).apply {
            textSize = 13f; setTextColor(TEXT); maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        }
        previewRow.addView(previewImg)
        previewRow.addView(previewName)
        previewRow.addView(TextView(this).apply {
            text = "✕"; textSize = 18f; setTextColor(MUTED); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener { pending = null; renderPreview() }
        })
        bottom.addView(previewRow)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        row.addView(TextView(this).apply {
            text = "📎"; textSize = 22f; setTextColor(MUTED); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(44))
            setOnClickListener { pickFile() }
        })
        input = EditText(this).apply {
            hint = "Сообщение..."
            setHintTextColor(MUTED); setTextColor(TEXT); textSize = 16f
            background = box(SURFACE, 24)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minLines = 1; maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(2); marginEnd = dp(8) }
        }
        row.addView(input)
        sendBtn = TextView(this).apply {
            text = "↑"; textSize = 22f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { send() }
        }
        row.addView(sendBtn)
        bottom.addView(row)

        main.addView(header)
        main.addView(scroll)
        main.addView(bottom)
        root.addView(main)

        drawerW = (resources.displayMetrics.widthPixels * 0.82).toInt()
        scrim = View(this).apply {
            setBackgroundColor(0x99000000.toInt()); visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            setOnClickListener { closeDrawer() }
        }
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SIDEBAR)
            layoutParams = FrameLayout.LayoutParams(drawerW, MATCH)
            visibility = View.GONE
            translationX = -drawerW.toFloat()
        }
        val dh = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(8), dp(8))
        }
        dh.addView(TextView(this).apply {
            text = "Чаты"; textSize = 18f; setTextColor(TEXT); typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        dh.addView(TextView(this).apply {
            text = "＋"; textSize = 26f; setTextColor(TEXT); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { newChat(); closeDrawer() }
        })
        drawer.addView(dh)
        historyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(8))
        }
        val hs = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f) }
        hs.addView(historyBox, LinearLayout.LayoutParams(MATCH, WRAP))
        drawer.addView(hs)
        drawer.addView(TextView(this).apply {
            text = "⚙ Токен"; textSize = 14f; setTextColor(MUTED)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            setOnClickListener { showTokenDialog() }
        })
        root.addView(scrim)
        root.addView(drawer)
        setContentView(root)
    }

    private fun openDrawer() {
        refreshHistory()
        scrim.visibility = View.VISIBLE
        drawer.visibility = View.VISIBLE
        drawer.translationX = -drawerW.toFloat()
        drawer.animate().translationX(0f).setDuration(180).start()
    }

    private fun closeDrawer() {
        scrim.visibility = View.GONE
        drawer.animate().translationX(-drawerW.toFloat()).setDuration(150)
            .withEndAction { drawer.visibility = View.GONE }.start()
    }

    private fun refreshHistory() {
        historyBox.removeAllViews()
        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        for (c in chats) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(6), dp(10))
                if (c.id == current.id) background = box(0xFF2A2A2A.toInt(), 10)
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(2) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            }
            col.addView(TextView(this).apply {
                text = c.title; textSize = 14f; setTextColor(TEXT)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            col.addView(TextView(this).apply {
                text = fmt.format(Date(c.created)); textSize = 11f; setTextColor(MUTED)
            })
            row.addView(col)
            row.addView(TextView(this).apply {
                text = "✕"; textSize = 16f; setTextColor(MUTED); gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                setOnClickListener {
                    chats.remove(c)
                    if (chats.isEmpty()) newChat()
                    else if (current.id == c.id) { current = chats.first(); refreshHeader(); render() }
                    saveChats(); refreshHistory()
                }
            })
            row.setOnClickListener {
                current = c; saveChats(); closeDrawer(); refreshHeader(); render()
            }
            historyBox.addView(row)
        }
    }

    private fun newChat() {
        current = Chat(UUID.randomUUID().toString(), null, "Новый чат", current.model, current.mode, System.currentTimeMillis(), mutableListOf())
        chats.add(0, current)
        saveChats(); refreshHeader(); render()
    }

    private fun render() {
        chatBox.removeAllViews()
        for (m in current.msgs) {
            if (m.role == "user") {
                val t = if (m.attName == null) m.content else (if (m.content.isEmpty()) "📎 ${m.attName}" else "${m.content}\n📎 ${m.attName}")
                chatBox.addView(TextView(this).apply {
                    text = t; textSize = 16f; setTextColor(TEXT)
                    background = box(SURFACE, 20)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setTextIsSelectable(true)
                    layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                        gravity = Gravity.END; topMargin = dp(6); bottomMargin = dp(6)
                    }
                })
            } else {
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6); bottomMargin = dp(6) }
                }
                if (m.reasoning.isNotEmpty()) {
                    col.addView(TextView(this).apply {
                        text = "💭 " + m.reasoning; textSize = 13f; setTextColor(MUTED)
                        maxLines = 6; ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, 0, 0, dp(4))
                    })
                }
                col.addView(TextView(this).apply {
                    text = if (m.content.isEmpty()) "▋" else m.content
                    textSize = 16f; setTextColor(TEXT)
                    setLineSpacing(0f, 1.15f); setTextIsSelectable(true)
                })
                chatBox.addView(col)
            }
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun pickModel() {
        val list = MODELS.toMutableList()
        if (!list.contains(current.model)) list.add(0, current.model)
        AlertDialog.Builder(this).setTitle("Модель")
            .setSingleChoiceItems(list.toTypedArray(), list.indexOf(current.model)) { d, i ->
                current.model = list[i]; saveChats(); refreshHeader(); d.dismiss()
            }
            .setNeutralButton("Своя...") { _, _ ->
                val et = EditText(this).apply {
                    setText(current.model); setTextColor(TEXT)
                    background = box(SURFACE, 12); setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                AlertDialog.Builder(this).setTitle("Своя модель").setView(et)
                    .setPositiveButton("ОК") { _, _ ->
                        val s = et.text.toString().trim()
                        if (s.isNotEmpty()) { current.model = s; saveChats(); refreshHeader() }
                    }.setNegativeButton("Отмена", null).show()
            }.show()
    }

    private fun pickMode() {
        val labels = Mode.values().map { it.label }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Уровень раздумий")
            .setSingleChoiceItems(labels, current.mode.ordinal) { d, i ->
                current.mode = Mode.values()[i]; saveChats(); refreshHeader(); d.dismiss()
            }.show()
    }

    private fun showTokenDialog() {
        val et = EditText(this).apply {
            setText(token); setTextColor(TEXT); setHintTextColor(MUTED)
            background = box(SURFACE, 12); setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textSize = 13f
        }
        AlertDialog.Builder(this).setTitle("Токен Qwen").setView(et)
            .setPositiveButton("Сохранить") { _, _ -> token = et.text.toString().trim() }
            .setNegativeButton("Отмена", null).show()
    }

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }, REQ_FILE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != REQ_FILE || res != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (raw.size > MAX_ATT) { toast("Файл больше 25 МБ"); return }
            var name = "file"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            pending = Att(raw, name, mime)
            renderPreview()
        } catch (e: Exception) { toast("Не удалось прочитать файл: ${e.message}") }
    }

    private fun renderPreview() {
        val p = pending
        if (p == null) { previewRow.visibility = View.GONE; return }
        previewRow.visibility = View.VISIBLE
        val kb = p.bytes.size / 1024
        if (p.mime.startsWith("image/")) {
            previewImg.visibility = View.VISIBLE
            previewImg.setImageBitmap(BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size))
            previewName.text = "${p.name} · $kb КБ"
        } else {
            previewImg.visibility = View.GONE
            previewName.text = "📄 ${p.name} · $kb КБ"
        }
    }

    private fun errText(raw: String): String {
        if (raw.isEmpty()) return "пустой ответ"
        try {
            val j = JSONObject(raw)
            val d = j.optString("detail")
            if (d.isNotEmpty() && d != "null") return d.take(200)
            val m = j.optString("message")
            if (m.isNotEmpty() && m != "null") return m.take(200)
            return raw.take(200)
        } catch (e: Exception) {
            return raw.take(200)
        }
    }

    private fun upload(p: Att, tok: String): Pair<String?, String?> {
        val part = MultipartBody.Part.createFormData("file", p.name, p.bytes.toRequestBody(p.mime.toMediaTypeOrNull()))
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addPart(part).build()
        val req = Request.Builder().url("$BASE/api/v1/files")
            .header("Authorization", "Bearer $tok")
            .header("Origin", BASE).header("Referer", "$BASE/")
            .post(body).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw RuntimeException("upload ${resp.code}: ${errText(raw)}")
            val j = JSONObject(raw)
            val d = j.optJSONObject("data") ?: j
            val id = d.optString("id").takeIf { it.isNotEmpty() && it != "null" }
            val url = d.optString("url").takeIf { it.startsWith("http") }
            return id to url
        }
    }

    private fun createChat(tok: String): String {
        val body = JSONObject().apply {
            put("chat", JSONObject().apply {
                put("id", ""); put("title", current.title)
                put("models", JSONArray().put(effModel(current)))
                put("params", JSONObject())
            })
            put("folder_id", JSONObject.NULL)
        }
        val req = Request.Builder().url("$BASE/api/v1/chats/new")
            .header("Authorization", "Bearer $tok")
            .header("Origin", BASE).header("Referer", "$BASE/")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw RuntimeException("new_chat ${resp.code}: ${errText(raw)}")
            val j = JSONObject(raw)
            return j.optJSONObject("data")?.optString("id")?.takeIf { it.isNotEmpty() } ?: j.optString("id")
        }
    }

    private fun stream(chatId: String, ai: Msg, tok: String) {
        val msgs = JSONArray()
        for (m in current.msgs) {
            if (m === ai) continue
            val o = JSONObject()
            o.put("role", if (m.role == "user") "user" else "assistant")
            o.put("content", m.content)
            msgs.put(o)
        }
        val body = JSONObject().apply {
            put("stream", true); put("version", "0.0.1")
            put("model", effModel(current)); put("messages", msgs)
        }
        val req = Request.Builder().url("$BASE/api/v1/chats/$chatId/completions")
            .header("Authorization", "Bearer $tok")
            .header("Origin", BASE).header("Referer", "$BASE/")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("chat ${resp.code}: ${errText(resp.body?.string().orEmpty())}")
            val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream()))
            while (true) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val s = line.substring(5).trim()
                if (s.isEmpty() || s == "[DONE]") continue
                try {
                    val j = JSONObject(s)
                    val c = j.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    val d = c.optJSONObject("delta") ?: continue
                    val rc = d.optString("reasoning_content")
                    if (rc.isNotEmpty()) { ai.reasoning += rc; runOnUiThread { render() } }
                    val t = d.optString("content")
                    if (t.isNotEmpty()) { ai.content += t; runOnUiThread { render() } }
                } catch (e: Exception) { Log.d("Qwen", "sse skip ${e.message}") }
            }
        }
    }

    private fun send() {
        val text = input.text.toString().trim()
        val att = pending
        if (text.isEmpty() && att == null) return
        if (token.isEmpty()) { showTokenDialog(); return }
        sendBtn.isEnabled = false
        val tok = token
        io.execute {
            var attId: String? = null
            var attUrl: String? = null
            if (att != null) {
                try {
                    val pair = upload(att, tok)
                    attId = pair.first
                    attUrl = pair.second
                    if (att.mime.startsWith("image/") && attUrl == null) throw RuntimeException("нет url картинки")
                } catch (e: Exception) {
                    runOnUiThread { toast("Ошибка загрузки: ${e.message}"); sendBtn.isEnabled = true }
                    return@execute
                }
            }
            val user = Msg("user", text, attName = att?.name, attType = att?.mime, attUrl = attUrl, attId = attId)
            val ai = Msg("assistant", "")
            current.msgs.add(user); current.msgs.add(ai)
            if (current.title == "Новый чат" && text.isNotEmpty()) current.title = text.take(42)
            saveChats()
            runOnUiThread { input.setText(""); pending = null; renderPreview(); render() }
            try {
                val remote = current.remote ?: createChat(tok).also { current.remote = it }
                stream(remote, ai, tok)
            } catch (e: Exception) {
                ai.content = "Ошибка: ${e.message}"
                runOnUiThread { render() }
            } finally {
                saveChats()
                runOnUiThread { sendBtn.isEnabled = true }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawer.visibility == View.VISIBLE) closeDrawer() else super.onBackPressed()
    }
}
