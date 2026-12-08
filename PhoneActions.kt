package com.amine.app.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.amine.app.service.AppState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/** ينفذ أوامر المساعد على الهاتف. أي أمر فاشل يرجع ملاحظة قصيرة ينطقها المساعد. */
class PhoneActions(private val context: Context) {

    private data class Outcome(val ok: Boolean = true, val note: String? = null)

    /** تضبطه الخدمة لكل طلب: هل قال المستخدم صراحة «أرسل»؟ دونه يرفض whatsapp_send. */
    @Volatile
    var sendAllowed: Boolean = false

    /** يصبح true حين يحتاج الهاتف جواباً من المستخدم (اسم غامض أو غير موجود). */
    @Volatile
    var needsReply: Boolean = false

    suspend fun run(actions: List<JsonObject>): List<String> {
        val notes = mutableListOf<String>()
        for (action in actions.take(MAX_ACTIONS)) {
            val type = action.argStr("type")?.trim()?.lowercase() ?: continue
            val outcome = try {
                execute(type, action)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome(false, "تعذر تنفيذ أحد الأوامر.")
            }
            outcome.note?.let { notes += it }
            if (type != "wait" && type != "stop") {
                delay(if (type in OPENS) OPEN_DELAY_MS else STEP_DELAY_MS)
            }
        }
        return notes
    }

    private suspend fun execute(type: String, a: JsonObject): Outcome {
        return when (type) {
            "open_app" -> openApp(a.argStr("name"))
            "open_url" -> openUrl(a.argStr("url"))
            "web_search" -> a.argStr("query")
                ?.let { openUrl("https://www.google.com/search?q=" + Uri.encode(it)) }
                ?: Outcome(false)
            "open_maps" -> a.argStr("query")
                ?.let { launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(it)))) }
                ?: Outcome(false)
            "dial" -> a.argStr("number")
                ?.let { launch(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null))) }
                ?: Outcome(false)
            "compose_sms" -> composeSms(a.argStr("number"), a.argStr("text"))
            "whatsapp_write" -> whatsappWrite(a.argStr("contact"), a.argStr("text"))
            "whatsapp_send" -> whatsappSend()
            "set_alarm" -> setAlarm(a)
            "set_timer" -> setTimer(a)
            "open_settings" -> openSettings(a.argStr("page"))
            "system" -> accessibility { it.global(a.argStr("action").orEmpty()) }
            "click" -> accessibility { it.clickText(a.argStr("text").orEmpty()) }
            "type" -> accessibility { it.typeText(a.argStr("text").orEmpty()) }
            "scroll" -> accessibility { it.scroll(a.argStr("direction") != "up") }
            "wait" -> {
                delay((a.argInt("seconds") ?: 1).coerceIn(1, 10) * 1000L)
                Outcome()
            }
            "stop" -> Outcome()
            else -> Outcome(false, "أمر غير معروف.")
        }
    }

    // ───────────────────────── فتح الشاشات والتطبيقات ─────────────────────────

    private fun launch(intent: Intent): Outcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            // دون هذه الصلاحية قد يمنع أندرويد فتح الشاشات والتطبيق في الخلفية بصمت.
            if (!AppState.visible && !Settings.canDrawOverlays(context)) {
                Outcome(true, OVERLAY_HINT)
            } else {
                Outcome()
            }
        } catch (e: Exception) {
            Outcome(false, "لا يوجد تطبيق يستطيع تنفيذ ذلك.")
        }
    }

    private fun openUrl(url: String?): Outcome {
        val u = url?.trim().orEmpty()
        if (!(u.startsWith("https://") || u.startsWith("http://"))) {
            return Outcome(false, "الرابط غير صالح.")
        }
        return launch(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
    }

    private fun composeSms(number: String?, text: String?): Outcome {
        if (number == null) return Outcome(false)
        val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
            .putExtra("sms_body", text.orEmpty())
        return launch(intent)
    }

    private fun setAlarm(a: JsonObject): Outcome {
        val hour = a.argInt("hour") ?: return Outcome(false)
        val minute = a.argInt("minute") ?: 0
        if (hour !in 0..23 || minute !in 0..59) return Outcome(false, "وقت المنبه غير صالح.")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a.argStr("label").orEmpty())
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return launch(intent)
    }

    private fun setTimer(a: JsonObject): Outcome {
        val seconds = a.argInt("seconds") ?: return Outcome(false)
        if (seconds !in 1..86_400) return Outcome(false, "مدة المؤقت غير صالحة.")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a.argStr("label").orEmpty())
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return launch(intent)
    }

    private fun openSettings(page: String?): Outcome {
        val action = when (page?.trim()?.lowercase()) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return launch(Intent(action))
    }

    private fun openApp(name: String?): Outcome {
        val query = name?.trim().orEmpty()
        if (query.isEmpty()) return Outcome(false)
        val pkg = findPackage(query) ?: return Outcome(false, "لم أجد تطبيقاً باسم $query.")
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return Outcome(false, "لا أستطيع فتح $query.")
        return launch(intent)
    }

    /** فتح سريع بلا نموذج: يفتح التطبيق فقط إن طابق اسمه تماماً، وإلا يرجع false ليتولى النموذج الطلب. */
    fun openExact(name: String): Boolean {
        val pkg = findPackage(name, exactOnly = true) ?: return false
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return launch(intent).ok
    }

    /** يفتح تطبيق ذكاء اصطناعي بالاسم (مطابقة مرنة) لمهمة «ابدأ». */
    fun openByName(name: String): Boolean {
        val pkg = findPackage(name) ?: return false
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return launch(intent).ok
    }

    private fun findPackage(query: String, exactOnly: Boolean = false): String? {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = pm.queryIntentActivities(main, 0)
        val q = ArabicText.normalize(query)
        val alias = ALIASES[q]
        var best: String? = null
        var bestScore = 0
        var bestLength = Int.MAX_VALUE
        for (info in apps) {
            val label = ArabicText.normalize(info.loadLabel(pm).toString())
            if (label.isEmpty()) continue
            val score = maxOf(score(label, q), alias?.let { score(label, it) } ?: 0)
            if (score == 0 || (exactOnly && score < 3)) continue
            if (score > bestScore || (score == bestScore && label.length < bestLength)) {
                best = info.activityInfo.packageName
                bestScore = score
                bestLength = label.length
            }
        }
        return best
    }

    private fun score(label: String, q: String): Int = when {
        label == q -> 3
        q.length >= 3 && label.contains(q) -> 2
        label.length >= 3 && q.contains(label) -> 2
        else -> 0
    }

    // ───────────────────────── واتساب ─────────────────────────

    private sealed interface Lookup {
        data class Found(val digits: String, val name: String) : Lookup
        data class Ambiguous(val labels: List<String>) : Lookup
        data object NotFound : Lookup
        data object NoPermission : Lookup
    }

    private data class Candidate(val contactId: Long, val name: String, val digits: String)

    private fun whatsappPackage(): String? {
        val pm = context.packageManager
        return listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pm.getLaunchIntentForPackage(it) != null }
    }

    /** يفتح محادثة الشخص في واتساب ويكتب النص في خانة الرسالة، دون أي إرسال. */
    private fun whatsappWrite(contact: String?, text: String?): Outcome {
        val who = contact?.trim().orEmpty()
        if (who.isEmpty()) return Outcome(false, "لم أفهم لمن أكتب الرسالة.")
        val pkg = whatsappPackage() ?: return Outcome(false, "واتساب غير مثبت على هاتفك.")
        val looksLikeNumber = who.all { it.isDigit() || it in "+- " } && who.count { it.isDigit() } >= 7
        val target: Lookup = if (looksLikeNumber) {
            toWhatsappDigits(who)?.let { Lookup.Found(it, who) } ?: Lookup.NotFound
        } else {
            findContact(who)
        }
        return when (target) {
            is Lookup.NoPermission ->
                Outcome(false, "أحتاج صلاحية جهات الاتصال لأجد الاسم. فعّلها من بطاقة المساعد في الإعدادات.")
            is Lookup.NotFound -> {
                needsReply = true
                Outcome(false, "لم أجد «$who» في جهات اتصالك. قل لي الاسم كما هو محفوظ أو رقمه.")
            }
            is Lookup.Ambiguous -> {
                needsReply = true
                Outcome(false, "عندي أكثر من جهة بهذا الاسم: ${target.labels.joinToString("، ")}. أي واحد تقصد؟")
            }
            is Lookup.Found -> {
                val body = text?.takeIf { it.isNotBlank() }
                val url = "https://wa.me/${target.digits}" +
                    (if (body == null) "" else "?text=" + Uri.encode(body))
                launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg))
            }
        }
    }

    /**
     * يضغط زر الإرسال في واتساب. مقفل في الكود: لا يعمل إلا إذا قال المستخدم صراحة «أرسل»
     * (تضبط الخدمة [sendAllowed])، ولا يضغط إلا زر الإرسال داخل واتساب نفسه.
     */
    private suspend fun whatsappSend(): Outcome {
        if (!sendAllowed) return Outcome(false, "لن أرسل إلا إذا طلبت مني الإرسال صراحةً.")
        val service = AmineAccessibilityService.instance
            ?: return Outcome(false, "فعّل خدمة التحكم لأمين من إعدادات إمكانية الوصول أولاً.")
        for (attempt in 1..SEND_TRIES) {
            if (service.sendWhatsApp()) return Outcome()
            delay(SEND_RETRY_MS)
        }
        return Outcome(false, "لم أجد زر الإرسال. تأكد أن الرسالة مكتوبة في محادثة واتساب المفتوحة.")
    }

    private fun findContact(query: String): Lookup {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return Lookup.NoPermission
        val q = ArabicText.normalize(query)
        if (q.isEmpty()) return Lookup.NotFound
        // نفضّل جهات الاتصال التي لها حساب واتساب (رقمها الدولي الصحيح جاهز)، ثم أرقام الهاتف العادية.
        val viaWhatsapp = pick(q, readWhatsappContacts())
        if (viaWhatsapp !is Lookup.NotFound) return viaWhatsapp
        return pick(q, readPhoneContacts())
    }

    private fun readWhatsappContacts(): List<Candidate> {
        val out = ArrayList<Candidate>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.Data.DISPLAY_NAME,
                    ContactsContract.Data.DATA1
                ),
                ContactsContract.Data.MIMETYPE + "=?",
                arrayOf(WA_PROFILE_MIME),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val jid = c.getString(2).orEmpty()
                    if (!jid.endsWith("@s.whatsapp.net")) continue
                    val digits = jid.substringBefore('@').filter { it.isDigit() }
                    if (digits.length !in 8..15) continue
                    out += Candidate(c.getLong(0), c.getString(1).orEmpty(), digits)
                }
            }
        }
        return out
    }

    private fun readPhoneContacts(): List<Candidate> {
        val out = ArrayList<Candidate>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val digits = toWhatsappDigits(c.getString(2).orEmpty()) ?: continue
                    out += Candidate(c.getLong(0), c.getString(1).orEmpty(), digits)
                }
            }
        }
        return out
    }

    /** يختار أفضل تطابق للاسم. إن تساوى شخصان مختلفان فالنتيجة «غامض» ولا نخمّن أبداً لمن نكتب. */
    private fun pick(q: String, all: List<Candidate>): Lookup {
        val scored = all
            .map { it to nameScore(ArabicText.normalize(it.name), q) }
            .filter { it.second > 0 }
        if (scored.isEmpty()) return Lookup.NotFound
        val top = scored.maxOf { it.second }
        val unique = scored.filter { it.second == top }.map { it.first }.distinctBy { it.digits }
        if (unique.map { it.contactId }.distinct().size > 1) {
            val names = unique.map { it.name }
            val labels = if (names.distinct().size == names.size) names
            else unique.map { "${it.name} (ينتهي بـ ${it.digits.takeLast(2)})" }
            return Lookup.Ambiguous(labels.take(4))
        }
        val one = unique.first()
        return Lookup.Found(one.digits, one.name)
    }

    private fun nameScore(name: String, q: String): Int {
        if (name.isEmpty()) return 0
        if (name == q) return 4
        if (name.startsWith("$q ") || q.startsWith("$name ")) return 3
        val nameTokens = name.split(' ')
        val qTokens = q.split(' ')
        if (qTokens.all { t -> nameTokens.any { it == t || (t.length >= 3 && it.startsWith(t)) } }) return 2
        return if (q.length >= 3 && name.contains(q)) 1 else 0
    }

    private fun asciiDigits(s: String): String = buildString {
        for (ch in s) {
            if (ch == '+') {
                if (isEmpty()) append('+')
            } else {
                val d = Character.digit(ch, 10)
                if (d >= 0) append('0' + d)
            }
        }
    }

    /** يحوّل رقماً (محلياً أو دولياً) إلى الصيغة الدولية بلا + التي يفهمها رابط wa.me. */
    private fun toWhatsappDigits(raw: String): String? {
        val n = asciiDigits(raw)
        val out = when {
            n.startsWith("+") -> n.drop(1)
            n.startsWith("00") -> n.drop(2)
            else -> {
                val cc = countryCode() ?: return null
                if (n.startsWith(cc) && n.length >= cc.length + 8) n
                else cc + n.trimStart('0')
            }
        }
        return out.takeIf { it.length in 8..15 }
    }

    private fun countryCode(): String? {
        val tm = context.getSystemService(TelephonyManager::class.java)
        val iso = listOf(tm?.simCountryIso, tm?.networkCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() }
            ?.uppercase(Locale.ROOT)
        return iso?.let { CALLING_CODES[it] }
    }

    // ───────────────────────── التحكم عبر إمكانية الوصول ─────────────────────────

    private fun accessibility(block: (AmineAccessibilityService) -> Boolean): Outcome {
        val service = AmineAccessibilityService.instance
            ?: return Outcome(false, "فعّل خدمة التحكم لأمين من إعدادات إمكانية الوصول أولاً.")
        return if (block(service)) Outcome() else Outcome(false, "لم أستطع تنفيذ ذلك على الشاشة.")
    }

    private companion object {
        const val MAX_ACTIONS = 8
        const val OPEN_DELAY_MS = 1500L
        const val STEP_DELAY_MS = 400L
        const val SEND_TRIES = 8
        const val SEND_RETRY_MS = 500L
        const val WA_PROFILE_MIME = "vnd.android.cursor.item/vnd.com.whatsapp.profile"

        val CALLING_CODES: Map<String, String> = mapOf(
            "DZ" to "213", "MA" to "212", "TN" to "216", "LY" to "218", "EG" to "20",
            "SD" to "249", "MR" to "222", "SO" to "252", "SA" to "966", "AE" to "971",
            "QA" to "974", "KW" to "965", "BH" to "973", "OM" to "968", "JO" to "962",
            "LB" to "961", "SY" to "963", "IQ" to "964", "PS" to "970", "YE" to "967",
            "TR" to "90", "FR" to "33", "ES" to "34", "IT" to "39", "DE" to "49",
            "GB" to "44", "US" to "1", "CA" to "1"
        )
        const val OVERLAY_HINT =
            "إن لم يفتح التطبيق، فعّل خيار العرض فوق التطبيقات لأمين من إعدادات المساعد."

        val OPENS = setOf(
            "open_app", "open_url", "web_search", "open_maps",
            "dial", "compose_sms", "whatsapp_write", "open_settings", "set_alarm", "set_timer"
        )

        val ALIASES: Map<String, String> = mapOf(
            "يوتيوب" to "youtube",
            "واتساب" to "whatsapp",
            "الواتساب" to "whatsapp",
            "الواتس" to "whatsapp",
            "اليوتيوب" to "youtube",
            "واتس اب" to "whatsapp",
            "فيسبوك" to "facebook",
            "فيس بوك" to "facebook",
            "انستقرام" to "instagram",
            "انستغرام" to "instagram",
            "تيليجرام" to "telegram",
            "تلغرام" to "telegram",
            "تويتر" to "twitter",
            "تيك توك" to "tiktok",
            "سناب شات" to "snapchat",
            "سناب" to "snapchat",
            "كروم" to "chrome",
            "كاميرا" to "camera",
            "الكاميرا" to "camera",
            "الاعدادات" to "settings",
            "اعدادات" to "settings",
            "خرائط" to "maps",
            "الخرائط" to "maps",
            "جيميل" to "gmail",
            "الساعه" to "clock",
            "ساعه" to "clock",
            "الاله الحاسبه" to "calculator",
            "حاسبه" to "calculator",
            "المعرض" to "gallery",
            "الصور" to "photos",
            "بلاي ستور" to "play store",
            "متجر بلاي" to "play store",
            "ديسكورد" to "discord",
            "نتفلكس" to "netflix",
            "سبوتيفاي" to "spotify"
        ).mapKeys { ArabicText.normalize(it.key) }
    }
}


/** ملف نصي اختاره المستخدم ليُرسل إلى الذكاء الآخر، مرحلةً من مراحل العمل. */
data class RelayFile(val name: String, val text: String)

/** مجلد الملفات الداخلي للتطبيق: تُنسخ إليه الملفات المختارة وتُرتَّب بأسمائها (01-، 02-…). */
object RelayFiles {
    private const val MAX_FILE_BYTES = 2_000_000
    private val marker = Regex("\\{\\{\\s*FILE\\s*:\\s*(.+?)\\s*\\}\\}")

    private fun dir(context: Context): File = File(context.filesDir, "relay").apply { mkdirs() }

    fun names(context: Context): List<String> =
        dir(context).listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sortedBy { it.lowercase() }
            .orEmpty()

    fun list(context: Context): List<RelayFile> =
        dir(context).listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.name.lowercase() }
            ?.map { RelayFile(it.name, runCatching { it.readText() }.getOrDefault("")) }
            .orEmpty()

    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { runCatching { it.delete() } }
    }

    /** ينسخ الملف المختار؛ يرجع اسمه المحفوظ، أو null إن لم يكن نصاً سليماً أو تجاوز 2 ميغابايت. */
    fun import(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        var display = uri.lastPathSegment?.substringAfterLast('/') ?: "file.txt"
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.takeIf { it.isNotBlank() }?.let { display = it }
                }
            }
        }
        val safe = display.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(80).ifBlank { "file.txt" }
        val bytes: ByteArray = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                var tooBig = false
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_FILE_BYTES) {
                        tooBig = true
                        break
                    }
                    out.write(buffer, 0, n)
                }
                if (tooBig) null else out.toByteArray()
            }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        if (bytes.take(2000).any { it.toInt() == 0 }) return null
        File(dir(context), safe).writeBytes(bytes)
        return safe
    }

    /** يستبدل {{FILE:الاسم}} بنص الملف الكامل. */
    fun expand(text: String, files: List<RelayFile>): String =
        marker.replace(text) { match ->
            val wanted = match.groupValues[1].trim()
            val file = files.firstOrNull { it.name == wanted }
                ?: files.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
                ?: files.firstOrNull {
                    it.name.substringBeforeLast('.').equals(wanted.substringBeforeLast('.'), ignoreCase = true)
                }
            file?.text ?: "(الملف «$wanted» غير موجود)"
        }

    /** يقسم الرسالة الكبيرة عند نهايات الأسطر إلى أجزاء لا يتجاوز كل منها [maxChars]. */
    fun split(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val out = ArrayList<String>()
        var from = 0
        while (from < text.length) {
            var to = minOf(from + maxChars, text.length)
            if (to < text.length) {
                val newline = text.lastIndexOf('\n', to - 1)
                if (newline > from + maxChars / 2) to = newline + 1
            }
            out += text.substring(from, to)
            from = to
        }
        return out
    }

    /** يضيف ترقيم الأجزاء حين تُرسل الرسالة على دفعات. */
    fun frame(part: String, index: Int, total: Int): String = when {
        total <= 1 -> part
        index == 0 ->
            "الرسالة طويلة وستصلك في $total أجزاء. لا تبدأ التنفيذ ولا تعلّق حتى يصلك الجزء الأخير؛ " +
                "ردّ على كل جزء قبل الأخير بكلمة «تم» فقط.\n\n(الجزء 1 من $total)\n$part"
        index == total - 1 ->
            "(الجزء $total من $total — الأخير. ابدأ التنفيذ الآن بعد قراءة كل الأجزاء)\n$part"
        else -> "(الجزء ${index + 1} من $total)\n$part"
    }
}
