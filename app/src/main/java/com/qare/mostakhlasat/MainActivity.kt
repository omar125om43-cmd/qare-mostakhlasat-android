package com.qare.mostakhlasat

import android.app.*
import android.os.Bundle
import android.content.*
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val navy = Color.rgb(16, 28, 51)
    private val gold = Color.rgb(217, 182, 101)
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var keyInput: EditText
    private val prefs by lazy { getSharedPreferences("qare", MODE_PRIVATE) }
    private val docs = mutableListOf<JSONObject>()

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) readFiles(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 24, 20, 24); setBackgroundColor(Color.rgb(245,246,248)) }
        scroll.addView(body)
        setContentView(scroll)
        val title = TextView(this).apply { text = "قارئ المستخلصات"; textSize = 25f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(12,24,12,24); setBackgroundColor(navy) }
        body.addView(title)
        keyInput = EditText(this).apply {
            hint = "مفتاح Gemini API"; textSize = 15f
            setText(prefs.getString("api_key", "") ?: "")
            inputType = 129
        }
        body.addView(keyInput, matchWrap())
        button("حفظ مفتاح Gemini") { prefs.edit().putString("api_key", keyInput.text.toString().trim()).apply(); status.text = "تم حفظ المفتاح على الجهاز" }
        button("رفع صور / PDF") { picker.launch(arrayOf("image/*", "application/pdf")) }
        button("تصدير Excel (CSV)") { exportCsv() }
        button("مسح النتائج") { docs.clear(); renderDocs() }
        status = TextView(this).apply { text = "جاهز لقراءة المستخلصات"; textSize = 15f; setTextColor(navy); setPadding(4,16,4,16) }
        body.addView(status)
        renderDocs()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 }
    private fun button(label: String, action: () -> Unit) {
        val b = Button(this).apply { text = label; textSize = 16f; setTextColor(navy); setBackgroundColor(gold); isAllCaps = false; setOnClickListener { action() } }
        body.addView(b, matchWrap())
    }
    private fun readFiles(uris: List<Uri>) {
        val key = keyInput.text.toString().trim()
        if (key.isBlank()) { status.text = "اكتب مفتاح Gemini واحفظه أولاً"; return }
        prefs.edit().putString("api_key", key).apply()
        status.text = "جاري قراءة ${uris.size} ملف... اترك التطبيق مفتوحًا"
        executor.execute {
            val newlyRead = mutableListOf<JSONObject>()
            val errors = mutableListOf<String>()
            for (uri in uris) {
                try {
                    val name = displayName(uri)
                    val mime = contentResolver.getType(uri) ?: if (name.endsWith(".pdf", true)) "application/pdf" else "image/jpeg"
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("تعذر فتح الملف")
                    val result = callGemini(bytes, mime, key)
                    val arr = result.optJSONArray("list") ?: JSONArray()
                    for (i in 0 until arr.length()) newlyRead.add(arr.getJSONObject(i))
                } catch (e: Exception) { errors.add("${displayName(uri)}: ${e.message ?: "خطأ غير معروف"}") }
            }
            runOnUiThread {
                docs.addAll(0, newlyRead)
                renderDocs()
                status.text = "تمت قراءة ${newlyRead.size} مستخلص" + if (errors.isNotEmpty()) "\nتعذر قراءة:\n" + errors.joinToString("\n") else ""
            }
        }
    }
    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "ملف"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        return name
    }
    private fun callGemini(bytes: ByteArray, mime: String, key: String): JSONObject {
        val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        val prompt = """اقرأ المستخلصات المرفقة وأرجع JSON فقط:
{"list":[{"contractor":"","project":"","date":"تاريخ حتى","no":"رقم المستخلص","ret":0,"items":[{"name":"بيان الأعمال كاملا","note":"خانة الملاحظات","price":0,"pq":0,"cq":0,"pp":0,"cp":0,"cur":0}]}]}
كل مستخلص عنصر مستقل. اقرأ الجدول من اليمين لليسار. الأهم اقرأ عمود "القيمة الإجمالية للأعمال المنفذة" وخذ مبلغ خانة "حالي" فقط. إذا خانة حالي فيها مبلغ رقمي أخرج البند واجعل cur نفس المبلغ دون إعادة حساب. إذا فارغة أو غير واضحة لا تستخرج البند ولا تخمن. ممنوع حساب cur من الكمية أو السعر أو النسبة. حافظ على العربي عربي والإنجليزي إنجليزي. name وصف البند كما هو وnote الملاحظة أو السطر الفرعي. ret نسبة ضمان الأعمال. لا تضف بندًا ليس له مبلغ حالي واضح."""
        val part = JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", b64))
        val textPart = JSONObject().put("text", prompt)
        val payload = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(part).put(textPart))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val models = listOf("gemini-2.0-flash-lite", "gemini-2.0-flash")
        var last = ""
        for (model in models) {
            for (attempt in 0..2) {
                try {
                    val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection)
                    conn.requestMethod = "POST"; conn.connectTimeout = 30000; conn.readTimeout = 90000
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-goog-api-key", key)
                    conn.doOutput = true
                    conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val response = stream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    if (code !in 200..299) {
                        last = "HTTP $code: $response"
                        if (code !in listOf(429, 500, 503, 504)) throw Exception(last)
                        Thread.sleep((1500L * (attempt + 1)))
                        continue
                    }
                    val root = JSONObject(response)
                    val parts = root.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                    val raw = parts.getJSONObject(0).optString("text")
                    return JSONObject(raw.substring(raw.indexOf("{"), raw.lastIndexOf("}") + 1))
                } catch (e: Exception) {
                    last = e.message ?: "تعذر الاتصال"
                    if (attempt == 2) break
                    Thread.sleep(1500L * (attempt + 1))
                }
            }
        }
        throw Exception("تعذرت القراءة بعد المحاولات: $last")
    }
    private fun renderDocs() {
        // Keep the static controls; redraw result section only.
        val start = 7
        while (body.childCount > start) body.removeViewAt(start)
        if (docs.isEmpty()) {
            body.addView(TextView(this).apply { text = "لا توجد مستخلصات مقروءة حتى الآن"; setTextColor(Color.DKGRAY); textSize = 16f; setPadding(4,20,4,20) })
            return
        }
        docs.forEachIndexed { index, d ->
            val items = d.optJSONArray("items") ?: JSONArray()
            var total = 0.0
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(14,14,14,14); setBackgroundColor(Color.WHITE) }
            val head = TextView(this).apply {
                text = "${d.optString("contractor")} — مستخلص ${d.optString("no")}\n${d.optString("project")}"
                textSize = 17f; setTextColor(navy)
            }
            card.addView(head)
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val raw = item.opt("cur")
                val amount = raw.toString().replace(",", "").toDoubleOrNull()
                if (amount == null) continue
                total += amount
                card.addView(TextView(this).apply {
                    text = "${item.optString("name")} ${item.optString("note")}\nحالي: ${"%,.2f".format(amount)}"
                    textSize = 14f; setTextColor(Color.DKGRAY); setPadding(0,10,0,10)
                })
            }
            val ret = d.optDouble("ret", 0.0)
            card.addView(TextView(this).apply {
                text = "إجمالي حالي: ${"%,.2f".format(total)}\nضمان الأعمال ${ret}%: ${"%,.2f".format(total*ret/100)}\nالصافي: ${"%,.2f".format(total-total*ret/100)}"
                textSize = 16f; setTextColor(navy)
            })
            body.addView(card, matchWrap())
        }
    }
    private fun exportCsv() {
        if (docs.isEmpty()) { status.text = "لا توجد بيانات للتصدير"; return }
        try {
            val file = File(cacheDir, "mostakhlasat.csv")
            file.bufferedWriter(Charsets.UTF_8).use { out ->
                out.write("\uFEFFالمقاول,المشروع,رقم المستخلص,البند,الملاحظة,قيمة حالي\n")
                for (d in docs) {
                    val items = d.optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val it = items.getJSONObject(i)
                        val cur = it.optString("cur")
                        if (cur.isBlank()) continue
                        val fields = listOf(d.optString("contractor"), d.optString("project"), d.optString("no"), it.optString("name"), it.optString("note"), cur)
                        out.write(fields.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" } + "\n")
                    }
                }
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.provider", file)
            val intent = Intent(Intent.ACTION_SEND).apply { type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            startActivity(Intent.createChooser(intent, "تصدير بيانات المستخلصات"))
        } catch (e: Exception) { status.text = "خطأ التصدير: ${e.message}" }
    }
}
