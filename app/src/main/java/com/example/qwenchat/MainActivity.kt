package com.example.qwenchat

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Base64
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

private const val BASE = "https://api.groq.com/openai/v1"
private const val REQ_FILE = 101
private const val MAX_ATT = 5 * 1024 * 1024

private val MODELS = listOf(
    "qwen/qwen3.8-27b",
    "qwen/qwen3-32b",
    "openai/gpt-oss-120b",
    "openai/gpt-oss-20b",
    "llama-3.3-70b-versatile",
    "llama-3.1-8b-instant",
    "meta-llama/llama-4-scout-17b-16e-instruct",
    "meta-llama/llama-4-maverick-17b-128e-instruct"
)

private enum class Mode(val label: String, val effort: String) {
    FAST("Быстро", "none"),
    CONTINUOUS("Непрерывный", "medium"),
    DEEP("Глубоко", "high")
}

private data class Msg(
    var role: String,
    var content: String,
    var reasoning: String = "",
    var attName: String? = null,
    var attType: String? = null,
    var attB64: String? = null
)

private data class Chat(
    val id: String,
    var title: String,
    var model: String,
    var mode: Mode,
    val created: Long,
    val msgs: MutableList<Msg>
)

private data class Att(val bytes: ByteArray, val name: String, val mime: String)

private val C_BG = 0xFF0E0E12.toInt()
private val C_CARD = 0xFF18181F.toInt()
private val C_PILL = 0xFF27272F.toInt()
private val C_SURFACE = 0xFF24242C.toInt()
private val C_SIDEBAR = 0xFF141419.toInt()
private val C_TEXT = 0xFFECECF0.toInt()
private val C_MUTED = 0xFF9A9AA6.toInt()
private val C_PURPLE = 0xFFB59BFF.toInt()
private val C_DEEP_PURPLE = 0xFF3B0764.toInt()

class CosmicBarView(context: Context) : View(context) {
    private val barRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val stars = listOf(
        Triple(0.08f, 0.62f, 2.2f), Triple(0.14f, 0.34f, 1.2f),
        Triple(0.21f, 0.76f, 1.6f), Triple(0.27f, 0.42f, 1.1f),
        Triple(0.34f, 0.66f, 2.4f), Triple(0.40f, 0.28f, 1.4f),
        Triple(0.46f, 0.58f, 1.0f), Triple(0.52f, 0.80f, 1.8f),
        Triple(0.58f, 0.36f, 1.3f), Triple(0.64f, 0.56f, 2.6f),
        Triple(0.70f, 0.74f, 1.5f), Triple(0.76f, 0.32f, 1.2f),
        Triple(0.82f, 0.54f, 1.9f), Triple(0.88f, 0.72f, 1.2f),
        Triple(0.94f, 0.42f, 1.4f), Triple(0.18f, 0.55f, 0.9f),
        Triple(0.62f, 0.28f, 0.9f), Triple(0.92f, 0.62f, 1.0f)
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        barRect.set(0f, 0f, w, h)

        bgPaint.shader = LinearGradient(
            0f, 0f, w, 0f,
            intArrayOf(
                Color.parseColor("#6E5BFF"),
                Color.parseColor("#7B3FE4"),
                Color.parseColor("#4A1D96"),
                Color.parseColor("#2B1055")
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(barRect, r, r, bgPaint)

        borderPaint.style = Paint.Style.STROKE
        borderPaint.strokeWidth = 1.2f * resources.displayMetrics.density
        borderPaint.color = Color.parseColor("#30FFFFFF")
        canvas.drawRoundRect(barRect, r, r, borderPaint)

        val density = resources.displayMetrics.density
        starPaint.style = Paint.Style.FILL
        for ((xf, yf, radDp) in stars) {
            val cx = w * xf
            val cy = h * yf
            val rad = radDp * density
            starPaint.color = Color.argb(235, 255, 255, 255)
            canvas.drawCircle(cx, cy, rad, starPaint)
            starPaint.color = Color.argb(65, 215, 190, 255)
            canvas.drawCircle(cx, cy, rad * 2.3f, starPaint)
        }
    }
}

class MainActivity : Activity() {
    private val client = OkHttpClient()
    private val io = Executors.newSingleThreadExecutor()
    private val chats = mutableListOf<Chat>()
    private lateinit var current: Chat
    private var pending: Att? = null
    private var lastRender = 0L

    private lateinit var chatBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var actionBtn: TextView
    private lateinit var modeTitle: TextView
    private lateinit var modelSub: TextView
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

    private var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) { prefs.edit().putString("api_key", v).apply() }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        loadChats()
        build()
        refreshHeader()
        render()
        if (apiKey.isEmpty()) showKeyDialog()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(color: Int, r: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun shortModel(id: String): String = when (id) {
        "qwen/qwen3.8-27b" -> "Qwen 3.8 27B"
        "qwen/qwen3-32b" -> "Qwen3 32B"
        "openai/gpt-oss-120b" -> "GPT-OSS 120B"
        "openai/gpt-oss-20b" -> "GPT-OSS 20B"
        "llama-3.3-70b-versatile" -> "Llama 3.3 70B"
        "llama-3.1-8b-instant" -> "Llama 3.1 8B"
        "meta-llama/llama-4-scout-17b-16e-instruct" -> "Llama 4 Scout"
        "meta-llama/llama-4-maverick-17b-128e-instruct" -> "Llama 4 Maverick"
        else -> id.substringAfter("/")
    }

    private fun loadChats() {
        val raw = if (chatsFile.exists()) chatsFile.readText() else null
        if (!raw.isNullOrEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val c = Chat(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        title = o.optString("title", "Новый чат"),
                        model = o.optString("model", MODELS[0]),
                        mode = try { Mode.valueOf(o.optString("mode", "CONTINUOUS")) } catch (e: Exception) { Mode.CONTINUOUS },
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
                            attB64 = if (m.isNull("attB64")) null else m.optString("attB64")
                        ))
                    }
                    chats.add(c)
                }
            } catch (e: Exception) { Log.e("Groq", "load", e) }
        }
        if (chats.isEmpty()) {
            current = Chat(UUID.randomUUID().toString(), "Новый чат", MODELS[0], Mode.CONTINUOUS, System.currentTimeMillis(), mutableListOf())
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
                    if (m.attB64 != null) mo.put("attB64", m.attB64)
                    mArr.put(mo)
                }
                o.put("msgs", mArr)
                arr.put(o)
            }
            chatsFile.writeText(arr.toString())
            prefs.edit().putString("active_id", current.id).apply()
        } catch (e: Exception) { Log.e("Groq", "save", e) }
    }

    private fun refreshHeader() {
        modeTitle.text = current.mode.label
        modelSub.text = shortModel(current.model) + " ›"
    }

    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(C_BG) }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }

        val header = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(72))
        }
        header.addView(TextView(this).apply {
            text = "☰"; textSize = 24f; setTextColor(C_TEXT); gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                marginStart = dp(8)
            }
            setOnClickListener { openDrawer() }
        })

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = box(C_PILL, 18)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            layoutParams = FrameLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.CENTER }
            setOnClickListener { pickModel() }
        }
        modeTitle = TextView(this).apply {
            textSize = 15f
            setTextColor(C_PURPLE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        modelSub = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFD2D2DC.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, 0)
        }
        pill.addView(modeTitle)
        pill.addView(modelSub)
        header.addView(pill)

        header.addView(TextView(this).apply {
            text = "+"; textSize = 28f; setTextColor(C_TEXT); gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(8)
            }
            setOnClickListener { newChat() }
        })

        scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            isFillViewport = true
            setBackgroundColor(C_BG)
        }
        chatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(12))
        }
        scroll.addView(chatBox, LinearLayout.LayoutParams(MATCH, WRAP))

        val bottomCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = box(C_CARD, 26)
            setPadding(dp(10), dp(8), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                marginStart = dp(12); marginEnd = dp(12); bottomMargin = dp(12)
            }
        }

        previewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = box(C_SURFACE, 16)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
        }
        previewImg = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) }
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        previewName = TextView(this).apply {
            textSize = 13f; setTextColor(C_TEXT); maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        }
        previewRow.addView(previewImg)
        previewRow.addView(previewName)
        previewRow.addView(TextView(this).apply {
            text = "✕"; textSize = 18f; setTextColor(C_MUTED); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener { pending = null; renderPreview() }
        })
        bottomCard.addView(previewRow)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        inputRow.addView(TextView(this).apply {
            text = "📎"; textSize = 22f; setTextColor(C_MUTED); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(44))
            setOnClickListener { pickFile() }
        })
        input = EditText(this).apply {
            hint = "Напишите сообщение..."
            setHintTextColor(C_MUTED)
            setTextColor(C_TEXT)
            textSize = 16f
            background = null
            setPadding(dp(6), dp(10), dp(6), dp(10))
            minLines = 1; maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { updateActionIcon() }
            })
        }
        inputRow.addView(input)
        bottomCard.addView(inputRow)

        val cosmicRow = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(46)).apply {
                topMargin = dp(8)
            }
            setOnClickListener { send() }
        }
        cosmicRow.addView(CosmicBarView(this).apply {
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        })
        actionBtn = TextView(this).apply {
            text = "∞"
            textSize = 25f
            setTextColor(C_DEEP_PURPLE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = circle(0xFFFFFFFF.toInt())
            elevation = dp(4).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(42), dp(42)).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(2)
            }
            setOnClickListener { send() }
        }
        cosmicRow.addView(actionBtn)
        bottomCard.addView(cosmicRow)

        main.addView(header)
        main.addView(scroll)
        main.addView(bottomCard)
        root.addView(main)

        drawerW = (resources.displayMetrics.widthPixels * 0.82).toInt()
        scrim = View(this).apply {
            setBackgroundColor(0xAA000000.toInt()); visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            setOnClickListener { closeDrawer() }
        }
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_SIDEBAR)
            layoutParams = FrameLayout.LayoutParams(drawerW, MATCH)
            visibility = View.GONE
            translationX = -drawerW.toFloat()
        }
        val dh = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(18), dp(8), dp(8))
        }
        dh.addView(TextView(this).apply {
            text = "Чаты"; textSize = 19f; setTextColor(C_TEXT); typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        dh.addView(TextView(this).apply {
            text = "＋"; textSize = 26f; setTextColor(C_TEXT); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { newChat(); closeDrawer() }
        })
        drawer.addView(dh)
        historyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), dp(8))
        }
        val hs = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f) }
        hs.addView(historyBox, LinearLayout.LayoutParams(MATCH, WRAP))
        drawer.addView(hs)
        drawer.addView(TextView(this).apply {
            text = "⚙ Groq API Key"
            textSize = 14f; setTextColor(C_MUTED)
            setPadding(dp(16), dp(14), dp(16), dp(18))
            setOnClickListener { showKeyDialog() }
        })
        root.addView(scrim)
        root.addView(drawer)
        setContentView(root)
    }

    private fun updateActionIcon() {
        actionBtn.text = if (input.text.toString().isNotBlank() || pending != null) "↑" else "∞"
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
                setPadding(dp(12), dp(10), dp(6), dp(10))
                if (c.id == current.id) background = box(0xFF23232C.toInt(), 12)
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(3) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            }
            col.addView(TextView(this).apply {
                text = c.title; textSize = 14f; setTextColor(C_TEXT)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            col.addView(TextView(this).apply {
                text = fmt.format(Date(c.created)) + " · " + shortModel(c.model)
                textSize = 11f; setTextColor(C_MUTED)
            })
            row.addView(col)
            row.addView(TextView(this).apply {
                text = "✕"; textSize = 16f; setTextColor(C_MUTED); gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                setOnClickListener {
                    chats.remove(c)
                    if (chats.isEmpty()) newChat()
                    else if (current.id == c.id) {
                        current = chats.first()
                        refreshHeader()
                        render()
                    }
                    saveChats()
                    refreshHistory()
                }
            })
            row.setOnClickListener {
                current = c
                saveChats()
                closeDrawer()
                refreshHeader()
                render()
            }
            historyBox.addView(row)
        }
    }

    private fun newChat() {
        current = Chat(UUID.randomUUID().toString(), "Новый чат", current.model, current.mode, System.currentTimeMillis(), mutableListOf())
        chats.add(0, current)
        saveChats()
        refreshHeader()
        render()
    }

    private fun render() {
        chatBox.removeAllViews()
        for (m in current.msgs) {
            if (m.role == "user") {
                val t = if (m.attName == null) m.content else (if (m.content.isEmpty()) "🖼 ${m.attName}" else "${m.content}\n🖼 ${m.attName}")
                chatBox.addView(TextView(this).apply {
                    text = t; textSize = 16f; setTextColor(C_TEXT)
                    background = box(C_SURFACE, 20)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setLineSpacing(0f, 1.1f)
                    setTextIsSelectable(true)
                    layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                        gravity = Gravity.END
                        topMargin = dp(6); bottomMargin = dp(6)
                    }
                })
            } else {
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        topMargin = dp(6); bottomMargin = dp(6)
                    }
                    setPadding(dp(4), 0, dp(4), 0)
                }
                if (m.reasoning.isNotEmpty()) {
                    col.addView(TextView(this).apply {
                        text = "💭 " + m.reasoning
                        textSize = 13f
                        setTextColor(C_PURPLE)
                        background = box(0xFF1D172A.toInt(), 12)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        maxLines = 8
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) }
                    })
                }
                col.addView(TextView(this).apply {
                    text = if (m.content.isEmpty()) "▋" else m.content
                    textSize = 16f
                    setTextColor(C_TEXT)
                    setLineSpacing(0f, 1.15f)
                    setTextIsSelectable(true)
                })
                chatBox.addView(col)
            }
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun renderThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastRender > 60) {
            lastRender = now
            runOnUiThread { render() }
        }
    }

    private fun pickModel() {
        val list = MODELS.toMutableList()
        if (!list.contains(current.model)) list.add(0, current.model)
        val labels = list.map { id ->
            val tag = if (id.contains("llama-4") || id.contains("vision")) "  ·  фото" else ""
            shortModel(id) + tag
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Модель Groq")
            .setSingleChoiceItems(labels, list.indexOf(current.model)) { d, i ->
                current.model = list[i]
                saveChats()
                refreshHeader()
                d.dismiss()
            }
            .setNeutralButton("Режим") { _, _ -> pickMode() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickMode() {
        val labels = Mode.values().map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Уровень раздумий")
            .setSingleChoiceItems(labels, current.mode.ordinal) { d, i ->
                current.mode = Mode.values()[i]
                saveChats()
                refreshHeader()
                d.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showKeyDialog() {
        val et = EditText(this).apply {
            setText(apiKey)
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            setHint("gsk_...")
            background = box(C_SURFACE, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textSize = 13f
        }
        AlertDialog.Builder(this)
            .setTitle("Groq API Key")
            .setView(et)
            .setPositiveButton("Сохранить") { _, _ -> apiKey = et.text.toString().trim() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }, REQ_FILE)
    }

    private fun compressImage(raw: ByteArray, mime: String): ByteArray {
        if (mime == "image/gif") return raw
        return try {
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
            val maxDim = 1280f
            val scale = maxOf(bmp.width / maxDim, bmp.height / maxDim, 1f)
            val w = (bmp.width / scale).toInt().coerceAtLeast(1)
            val h = (bmp.height / scale).toInt().coerceAtLeast(1)
            val scaled = if (scale > 1f) Bitmap.createScaledBitmap(bmp, w, h, true) else bmp
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            out.toByteArray()
        } catch (e: Exception) {
            raw
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != REQ_FILE || res != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (raw.size > MAX_ATT) { toast("Картинка больше 5 МБ"); return }
            var name = "image.jpg"
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
            var mime = contentResolver.getType(uri) ?: "image/jpeg"
            if (!mime.startsWith("image/")) { toast("Только изображения"); return }
            val bytes = compressImage(raw, mime)
            if (mime != "image/gif") mime = "image/jpeg"
            pending = Att(bytes, name, mime)
            renderPreview()
        } catch (e: Exception) {
            toast("Не удалось прочитать файл: ${e.message}")
        }
    }

    private fun renderPreview() {
        val p = pending
        if (p == null) {
            previewRow.visibility = View.GONE
            updateActionIcon()
            return
        }
        previewRow.visibility = View.VISIBLE
        val kb = p.bytes.size / 1024
        previewImg.visibility = View.VISIBLE
        previewImg.setImageBitmap(BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size))
        previewName.text = "${p.name} · $kb КБ"
        updateActionIcon()
    }

    private fun errText(raw: String): String {
        if (raw.isEmpty()) return "пустой ответ"
        try {
            val j = JSONObject(raw)
            val err = j.optJSONObject("error")
            if (err != null) {
                val m = err.optString("message")
                if (m.isNotEmpty()) return m.take(300)
            }
            val m = j.optString("message")
            if (m.isNotEmpty() && m != "null") return m.take(300)
            return raw.take(300)
        } catch (e: Exception) {
            return raw.take(300)
        }
    }

    private fun isReasoningModel(model: String): Boolean {
        val m = model.lowercase()
        return m.contains("qwen3") || m.contains("gpt-oss") || m.contains("r1") || m.contains("thinking")
    }

    private fun buildMessages(ai: Msg): JSONArray {
        val arr = JSONArray()
        for (m in current.msgs) {
            if (m === ai) continue
            val o = JSONObject()
            o.put("role", if (m.role == "user") "user" else "assistant")
            if (m.role == "user" && m.attB64 != null && m.attType != null) {
                val parts = JSONArray()
                if (m.content.isNotEmpty()) {
                    parts.put(JSONObject().put("type", "text").put("text", m.content))
                }
                parts.put(JSONObject().put("type", "image_url").put("image_url",
                    JSONObject().put("url", "data:${m.attType};base64,${m.attB64}")))
                o.put("content", parts)
            } else {
                var t = m.content
                if (m.attName != null) t = if (t.isEmpty()) "[фото]" else "$t\n[фото]"
                o.put("content", t)
            }
            arr.put(o)
        }
        return arr
    }

    private fun makeRequest(ai: Msg, key: String, withEffort: Boolean) =
        Request.Builder().url("$BASE/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .post(JSONObject().apply {
                put("model", current.model)
                put("messages", buildMessages(ai))
                put("stream", true)
                if (withEffort) put("reasoning_effort", current.mode.effort)
            }.toString().toRequestBody("application/json".toMediaType()))
            .build()

    private fun stream(ai: Msg, key: String) {
        val wantEffort = isReasoningModel(current.model)
        var resp = client.newCall(makeRequest(ai, key, wantEffort)).execute()
        if (!resp.isSuccessful && resp.code == 400 && wantEffort) {
            val errBody = resp.body?.string().orEmpty()
            resp.close()
            if (errBody.contains("reasoning", ignoreCase = true) || errBody.contains("unsupported", ignoreCase = true)) {
                resp = client.newCall(makeRequest(ai, key, false)).execute()
            } else {
                throw RuntimeException("Groq 400: ${errText(errBody)}")
            }
        }
        resp.use { r ->
            if (!r.isSuccessful) {
                throw RuntimeException("Groq ${r.code}: ${errText(r.body?.string().orEmpty())}")
            }
            val ct = r.header("Content-Type") ?: ""
            if (!ct.contains("event-stream")) {
                val raw = r.body?.string().orEmpty()
                val j = JSONObject(raw)
                val c = j.optJSONArray("choices")?.optJSONObject(0)
                val msg = c?.optJSONObject("message")
                val reason = msg?.optString("reasoning").orEmpty().ifEmpty { msg?.optString("reasoning_content").orEmpty() }
                if (reason.isNotEmpty()) ai.reasoning = reason
                ai.content = msg?.optString("content").orEmpty()
                runOnUiThread { render() }
                return
            }
            val reader = BufferedReader(InputStreamReader(r.body!!.byteStream()))
            while (true) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val s = line.substring(5).trim()
                if (s.isEmpty() || s == "[DONE]") continue
                try {
                    val j = JSONObject(s)
                    val c = j.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    val d = c.optJSONObject("delta") ?: continue
                    val rc = d.optString("reasoning").ifEmpty { d.optString("reasoning_content") }
                    if (rc.isNotEmpty()) {
                        ai.reasoning += rc
                        renderThrottled()
                    }
                    val t = d.optString("content")
                    if (t.isNotEmpty()) {
                        ai.content += t
                        renderThrottled()
                    }
                } catch (e: Exception) {
                    Log.d("Groq", "sse skip ${e.message}")
                }
            }
            runOnUiThread { render() }
        }
    }

    private fun send() {
        val text = input.text.toString().trim()
        val att = pending
        if (text.isEmpty() && att == null) {
            input.requestFocus()
            return
        }
        if (apiKey.isEmpty()) { showKeyDialog(); return }
        actionBtn.isEnabled = false
        val key = apiKey
        val b64 = if (att != null) Base64.encodeToString(att.bytes, Base64.NO_WRAP) else null
        val user = Msg("user", text, attName = att?.name, attType = att?.mime, attB64 = b64)
        val ai = Msg("assistant", "")
        current.msgs.add(user)
        current.msgs.add(ai)
        if (current.title == "Новый чат" && text.isNotEmpty()) current.title = text.take(42)
        saveChats()
        runOnUiThread {
            input.setText("")
            pending = null
            renderPreview()
            render()
        }
        io.execute {
            try {
                stream(ai, key)
            } catch (e: Exception) {
                ai.content = "Ошибка: ${e.message}"
                runOnUiThread {
                    render()
                    toast(ai.content)
                }
            } finally {
                saveChats()
                runOnUiThread {
                    actionBtn.isEnabled = true
                    updateActionIcon()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawer.visibility == View.VISIBLE) closeDrawer() else super.onBackPressed()
    }
}
