package com.infitax.browser.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.infitax.browser.model.BrowserTab
import com.infitax.browser.rust.RustCore
import com.infitax.browser.storage.BrowserStorage
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class LocalPageAi(
    private val activity: AppCompatActivity,
    private val storage: BrowserStorage,
    private val tabProvider: () -> BrowserTab?
) {
    fun show() {
        val tab = tabProvider()
        val wv = tab?.webView
        if (wv == null) {
            Toast.makeText(activity, "Open a page first", Toast.LENGTH_SHORT).show()
            return
        }

        val extractJs = "(function(){var a=document.querySelector('article')||document.querySelector('main')||document.body;return JSON.stringify({title:document.title||'',url:location.href,text:(a?a.innerText:'').slice(0,60000)});})()"
        wv.evaluateJavascript(extractJs) { raw ->
            val jsonStr = decodeJs(raw)
            val obj = try { JSONObject(jsonStr ?: "{}") } catch (_: Exception) { JSONObject() }
            val title = obj.optString("title", tab.title)
            val pageText = obj.optString("text", "")
            openSheet(title, pageText)
        }
    }

    private fun openSheet(title: String, pageText: String) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val statusTv = TextView(activity).apply {
            textSize = 12f
            setTextColor(0xFF94A3B8.toInt())
        }

        val outputTv = TextView(activity).apply {
            textSize = 14f
            setTextColor(0xFFF1F5F9.toInt())
            setTextIsSelectable(true)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }

        val scroll = ScrollView(activity).apply {
            addView(outputTv)
        }

        val questionEt = EditText(activity).apply {
            hint = "Ask anything about this page..."
            setSingleLine(true)
        }

        val btnRow1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnRow2 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }

        fun makeBtn(label: String, action: () -> Unit): Button = Button(activity).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        }

        fun runDescribe() {
            if (storage.useLocalLlmServer) {
                queryLocalServer(title, pageText, "Describe this page clearly in a short summary followed by 4 concise bullet points.", statusTv, outputTv)
                return
            }
            if (!RustCore.isAvailable()) {
                outputTv.text = "Rust core unavailable."
                return
            }
            val res = JSONObject(RustCore.summarizePage(title, pageText, 5))
            val words = res.optInt("wordCount", 0)
            val mins = res.optInt("readTimeMin", 1)
            statusTv.text = "Local Rust AI • $words words • ~$mins min read"
            val bullets = res.optJSONArray("bullets") ?: JSONArray()
            val sb = StringBuilder()
            sb.append(res.optString("summary")).append("\n\nKey Takeaways:\n")
            for (i in 0 until bullets.length()) {
                sb.append("• ").append(bullets.optString(i)).append("\n")
            }
            outputTv.text = sb.toString().trim()
        }

        fun runMode(mode: String, promptForLlm: String, label: String) {
            if (storage.useLocalLlmServer) {
                queryLocalServer(title, pageText, promptForLlm, statusTv, outputTv)
                return
            }
            statusTv.text = "Local Rust AI • $label"
            outputTv.text = if (RustCore.isAvailable()) {
                RustCore.answerFromPage(title, pageText, questionEt.text.toString(), mode)
            } else {
                "Rust core unavailable."
            }
        }

        btnRow1.addView(makeBtn("Describe") { runDescribe() })
        btnRow1.addView(makeBtn("Ask") {
            val q = questionEt.text.toString().trim()
            if (q.isEmpty()) {
                Toast.makeText(activity, "Type a question first", Toast.LENGTH_SHORT).show()
            } else {
                runMode("qa", q, "Answer")
            }
        })
        btnRow1.addView(makeBtn("Email") {
            runMode("email", "Write a concise, ready-to-send email summarizing this page.", "Email Draft")
        })

        btnRow2.addView(makeBtn("Post") {
            runMode("post", "Write a short, engaging social/WhatsApp post summarizing this page.", "Social Post")
        })
        btnRow2.addView(makeBtn("Notes") {
            runMode("notes", "Create clean structured study/action notes with numbered points from this page.", "Notes")
        })
        btnRow2.addView(makeBtn("LLM Setup") { showLlmConfigDialog() })

        root.addView(statusTv)
        root.addView(btnRow1)
        root.addView(btnRow2)
        root.addView(questionEt)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (activity.resources.displayMetrics.heightPixels * 0.40).toInt()))

        runDescribe()

        AlertDialog.Builder(activity)
            .setTitle("Infitax Page AI (Local)")
            .setView(root)
            .setPositiveButton("Copy") { _, _ ->
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Infitax AI", outputTv.text.toString()))
                Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Share") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, outputTv.text.toString())
                }
                activity.startActivity(Intent.createChooser(i, "Share AI Output"))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun queryLocalServer(
        title: String,
        pageText: String,
        instruction: String,
        statusTv: TextView,
        outputTv: TextView
    ) {
        statusTv.text = "Querying local LLM (${storage.localLlmEndpoint})..."
        outputTv.text = "Generating locally..."
        Thread {
            try {
                val url = URL(storage.localLlmEndpoint)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 3000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                val contextSlice = pageText.take(6000)
                val payload = JSONObject().apply {
                    put("model", "local-model")
                    put("temperature", 0.3)
                    put("max_tokens", 450)
                    put("messages", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "system")
                            put("content", "You are Infitax Browser's fast local assistant. Answer concisely based only on the provided webpage.")
                        })
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", "Page Title: $title\n\nPage Content:\n$contextSlice\n\nTask: $instruction")
                        })
                    })
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText() ?: ""
                val reply = JSONObject(body)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                activity.runOnUiThread {
                    statusTv.text = "Local GGUF / llama-server"
                    outputTv.text = reply.trim()
                }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    statusTv.text = "Local server offline — instant Rust AI fallback"
                    outputTv.text = if (RustCore.isAvailable()) {
                        RustCore.answerFromPage(title, pageText, instruction, "qa")
                    } else {
                        "Local server unreachable and Rust core unavailable."
                    }
                }
            }
        }.start()
    }

    private fun showLlmConfigDialog() {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val toggle = CheckBox(activity).apply {
            text = "Use local llama-server / GGUF endpoint when available"
            isChecked = storage.useLocalLlmServer
        }
        val endpointEt = EditText(activity).apply {
            hint = "http://127.0.0.1:8080/v1/chat/completions"
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setText(storage.localLlmEndpoint)
        }
        val note = TextView(activity).apply {
            text = "When off or unreachable, Infitax uses the built-in zero-latency Rust Page AI engine offline."
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }
        box.addView(toggle)
        box.addView(endpointEt)
        box.addView(note)

        AlertDialog.Builder(activity)
            .setTitle("Local LLM Settings")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                storage.useLocalLlmServer = toggle.isChecked
                val ep = endpointEt.text.toString().trim()
                if (ep.isNotEmpty()) storage.localLlmEndpoint = ep
                Toast.makeText(activity, "Saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun decodeJs(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return try {
            val v = JSONTokener(raw).nextValue()
            if (v is String) v else v.toString()
        } catch (_: Exception) {
            raw
        }
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()
}
