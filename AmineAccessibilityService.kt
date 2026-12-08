package com.amine.app.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * خدمة إمكانية الوصول: تسمح للمساعد بتنفيذ أوامر النظام (رجوع، الرئيسية…)
 * والضغط على عناصر الشاشة والكتابة، وبقراءة النصوص الظاهرة عندما تحتاج مهمة
 * من عدة خطوات أن ترى نتيجة الخطوة السابقة.
 *
 * حدود ثابتة في الكود: لا تُقرأ حقول كلمات المرور، ولا يُضغط (عبر clickText) على أزرار
 * الدفع أو الشراء أو الحذف أو الإرسال أو التحويل، ولا يُكتب في حقل كلمة مرور.
 * الاستثناءان الوحيدان لزر الإرسال، وكلاهما بطلب المستخدم الصريح:
 * sendWhatsApp داخل واتساب، وsendInAiApp داخل تطبيقات الذكاء الاصطناعي المسموحة وفقط أثناء مهمة «ابدأ».
 */
class AmineAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // بعد إعادة تشغيل الهاتف يتصل النظام بهذه الخدمة تلقائياً، فنحاول إيقاظ المساعد
        // من هنا. إن منع النظام ذلك يظهر إشعار «اضغط ليعود أمين» بدلاً منه.
        if (AssistantPrefs.isEnabled(this)) AssistantService.startIfAllowed(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun global(name: String): Boolean = when (name) {
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        "lock" -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        "screenshot" -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        else -> false
    }

    /** يضغط على أول عنصر ظاهر يحتوي النص. يرفض الأزرار الحساسة (دفع، حذف، إرسال…). */
    fun clickText(text: String): Boolean {
        if (text.isBlank() || isSensitive(text)) return false
        val root = rootInActiveWindow ?: return false
        var matches = root.findAccessibilityNodeInfosByText(text)
        // إن لم تجد مطابقة أندرويد المباشرة شيئاً (يحدث مع التشكيل/الهمزات أو حين يكون
        // النص في hintText فقط)، نعيد المحاولة بمطابقة نص مُطبَّعة على كامل الشجرة.
        if (matches.isNullOrEmpty()) {
            val found = ArrayList<AccessibilityNodeInfo>()
            findByNormalizedText(root, ArabicText.normalize(text), found)
            matches = found
        }
        // الأولوية للضغط المباشر على عنصر (أو أب له) قابل للضغط.
        for (node in matches) {
            if (isSensitive(node.text) || isSensitive(node.contentDescription)) continue
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (isSensitive(current.text) || isSensitive(current.contentDescription)) break
                if (current.isClickable && current.isEnabled) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        // احتياطاً: لمسة على مركز العنصر إن لم يوجد أب قابل للضغط (واجهات مخصصة).
        for (node in matches) {
            if (isSensitive(node.text) || isSensitive(node.contentDescription)) continue
            if (node.isVisibleToUser && tapCenter(node)) return true
        }
        return false
    }

    /**
     * يضغط زر «إرسال» في محادثة واتساب المفتوحة، وفي واتساب فقط (لا في أي تطبيق آخر).
     * لا يوجد الزر إلا إذا كانت خانة الرسالة غير فارغة، فلا يُرسل شيء فارغ.
     * يُستدعى فقط من whatsapp_send المقفل بنية المستخدم الصريحة (SendIntent).
     */
    fun sendWhatsApp(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return false
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        val target = byId?.firstOrNull { it.isVisibleToUser } ?: findSendButton(root) ?: return false
        var current: AccessibilityNodeInfo? = target
        while (current != null) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return tapCenter(target)
    }

    /** احتياطاً إن تغيّر معرّف الزر: عنصر ظاهر وصفه بالضبط «إرسال» أو Send. */
    private fun findSendButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser) {
            val label = node.contentDescription?.toString()?.let { ArabicText.normalize(it) }
            if (label == "ارسال" || label == "send") return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findSendButton(child)?.let { return it }
        }
        return null
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        // أغلب شاشات الدردشة لا تضع التركيز في حقل الكتابة تلقائياً بعد فتح المحادثة،
        // فإن لم يوجد حقل مركَّز عليه الآن نبحث عن أول حقل كتابة ظاهر وغير حقل كلمة مرور.
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditable(root)
            ?: return false
        if (target.isPassword) return false
        if (!target.isFocused) {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** أول حقل كتابة ظاهر وغير حقل كلمة مرور في الشجرة، يُستعمل حين لا يوجد تركيز مسبق. */
    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditable(child)?.let { return it }
        }
        return null
    }

    /** مطابقة احتياطية بنص مُطبَّع (تشكيل/همزات موحدة) على النص أو الوصف أو hintText. */
    private fun findByNormalizedText(
        node: AccessibilityNodeInfo,
        needle: String,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (needle.isBlank() || out.size >= 20) return
        val label = listOf(node.text, node.contentDescription, node.hintText)
            .firstOrNull { !it.isNullOrBlank() }
            ?.toString()
        if (label != null && ArabicText.normalize(label).contains(needle)) out += node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findByNormalizedText(child, needle, out)
        }
    }

    fun scroll(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findScrollable(root) ?: return false
        return node.performAction(
            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
    }

    /**
     * ملخص نصي لما يظهر الآن على الشاشة، يُرسل إلى الـ API فقط عندما تحتاج مهمة
     * من عدة خطوات أن ترى النتيجة. لا يتضمن حقول كلمات المرور.
     */
    fun snapshot(): String {
        val root = rootInActiveWindow ?: return "تعذر قراءة الشاشة الآن."
        val lines = ArrayList<String>()
        collect(root, lines, 0)
        return buildString {
            append("التطبيق الظاهر: ").append(root.packageName?.toString().orEmpty()).append('\n')
            if (lines.isEmpty()) {
                append("(لا توجد نصوص أو أزرار ظاهرة)")
            } else {
                lines.forEach { appendLine(it) }
            }
        }
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (out.size >= MAX_NODES || depth > MAX_DEPTH) return
        if (!node.isVisibleToUser) return
        if (node.isPassword) return

        val label = listOf(node.text, node.contentDescription, node.hintText)
            .firstOrNull { !it.isNullOrBlank() }
            ?.toString()
            ?.replace('\n', ' ')
            ?.trim()
            ?.take(MAX_LABEL)
        val kinds = ArrayList<String>(3)
        if (node.isClickable) kinds += "ضغط"
        if (node.isEditable) kinds += "حقل كتابة"
        if (node.isScrollable) kinds += "تمرير"

        if (label != null || node.isEditable) {
            val line = StringBuilder("- ")
            if (label != null) line.append('"').append(label).append('"')
            if (kinds.isNotEmpty()) line.append(" [").append(kinds.joinToString("، ")).append(']')
            out += line.toString()
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1)
        }
    }

    // ───────────────────────── مهمة «ابدأ» مع تطبيق ذكاء اصطناعي آخر ─────────────────────────

    /** يُفعَّل من الخدمة فقط أثناء مهمة بدأها المستخدم بقوله «ابدأ»، ويُطفأ عند انتهائها أو إيقافها. */
    @Volatile
    var relayArmed: Boolean = false

    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString()

    /**
     * نص الشاشة الظاهر بترتيبه من الأعلى إلى الأسفل (آخر [maxChars] حرفاً)، بلا حقول الكتابة ولا الأزرار القصيرة،
     * لقراءة رد الذكاء الآخر. لا يتضمن حقول كلمات المرور.
     */
    fun readScreenText(maxChars: Int): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        collectText(root, out, 0, arrayOf(""))
        return if (out.length > maxChars) out.substring(out.length - maxChars) else out.toString()
    }

    private fun collectText(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int, last: Array<String>) {
        if (depth > MAX_TEXT_DEPTH || out.length > TEXT_CAP) return
        if (!node.isVisibleToUser || node.isPassword) return
        if (!node.isEditable) {
            val label = labelOf(node)?.trim()
            if (!label.isNullOrEmpty() && label != last[0] && (!node.isClickable || label.length > 60)) {
                out.append(label).append('\n')
                last[0] = label
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, out, depth + 1, last)
        }
    }

    /** هل يظهر زر «إيقاف» التوليد؟ أي أن الذكاء الآخر ما زال يكتب رده. */
    fun isGenerating(): Boolean {
        val root = rootInActiveWindow ?: return false
        val found = ArrayList<AccessibilityNodeInfo>()
        collectMatching(root, 0, found) { node ->
            labelOf(node)?.let { ArabicText.normalize(it) in STOP_LABELS } == true
        }
        return found.isNotEmpty()
    }

    /**
     * يضغط زر «إرسال» في تطبيق ذكاء اصطناعي من القائمة المسموحة فقط، وفقط إن كانت مهمة «ابدأ» مفعّلة
     * ([relayArmed]). لا يضغط إلا عنصراً اسمه بالضبط «إرسال/Send»، فلا يضغط «إيقاف» ولا غيره.
     */
    fun sendInAiApp(): Boolean {
        if (!relayArmed) return false
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString().orEmpty() !in AI_APP_PACKAGES) return false
        val found = ArrayList<AccessibilityNodeInfo>()
        collectMatching(root, 0, found) { node ->
            labelOf(node)?.let { ArabicText.normalize(it) in SEND_LABELS } == true
        }
        // الأقرب إلى أسفل الشاشة (بجانب خانة الكتابة).
        val target = found.maxByOrNull { node ->
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            bounds.bottom
        } ?: return false
        var current: AccessibilityNodeInfo? = target
        while (current != null) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return tapCenter(target)
    }

    private fun labelOf(node: AccessibilityNodeInfo): String? =
        listOf(node.contentDescription, node.text).firstOrNull { !it.isNullOrBlank() }?.toString()

    private fun collectMatching(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<AccessibilityNodeInfo>,
        matches: (AccessibilityNodeInfo) -> Boolean
    ) {
        if (depth > MAX_TEXT_DEPTH || out.size >= 30) return
        if (node.isVisibleToUser && !node.isPassword && matches(node)) out += node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectMatching(child, depth + 1, out, matches)
        }
    }

    private fun tapCenter(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollable(child)?.let { return it }
        }
        return null
    }

    /** هل يحتوي النص كلمة دفع أو شراء أو حذف أو إرسال أو تحويل؟ */
    private fun isSensitive(text: CharSequence?): Boolean {
        if (text.isNullOrBlank()) return false
        val words = ArabicText.normalize(text.toString()).split(' ')
        return words.any { it in SENSITIVE }
    }

    companion object {
        private const val MAX_NODES = 60
        private const val MAX_DEPTH = 40
        private const val MAX_LABEL = 80

        private val SENSITIVE: Set<String> = setOf(
            "دفع", "ادفع", "الدفع", "شراء", "اشتر", "اشتري", "الشراء",
            "حذف", "احذف", "الحذف",
            "ارسال", "ارسل", "الارسال",
            "تاكيد", "اكد", "تحويل", "اشتراك", "اشترك",
            "pay", "buy", "purchase", "checkout", "order", "subscribe",
            "delete", "remove", "erase", "send", "submit", "confirm", "transfer"
        ).map { ArabicText.normalize(it) }.toSet()

        private const val MAX_TEXT_DEPTH = 80
        private const val TEXT_CAP = 60_000

        /** تطبيقات الذكاء الاصطناعي المسموح بالإرسال فيها أثناء مهمة «ابدأ». */
        val AI_APP_PACKAGES: Set<String> = setOf(
            "com.anthropic.claude",
            "com.openai.chatgpt",
            "com.google.android.apps.bard",
            "com.deepseek.chat"
        )

        private val SEND_LABELS: Set<String> = setOf(
            "send", "send message", "ارسال", "ارسال الرساله"
        ).map { ArabicText.normalize(it) }.toSet()

        private val STOP_LABELS: Set<String> = setOf(
            "stop", "stop response", "stop generating", "stop streaming", "stop answering",
            "ايقاف", "ايقاف الرد", "ايقاف التوليد"
        ).map { ArabicText.normalize(it) }.toSet()

        @Volatile
        var instance: AmineAccessibilityService? = null
            private set
    }
}
