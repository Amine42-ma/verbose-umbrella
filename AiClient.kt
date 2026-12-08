package com.amine.app.ai

import com.amine.app.data.model.ApiSettings

data class AiRequest(
    val system: String,
    val user: String,
    val maxTokens: Int
)

data class AiResponse(
    val text: String,
    /** true إذا توقف الرد لأنه بلغ الحد الأقصى من التوكنز (الكود غير مكتمل). */
    val truncated: Boolean
)

enum class ErrorKind {
    AUTH,            // مفتاح غير صالح
    QUOTA,           // انتهاء الرصيد
    RATE_LIMIT,      // تجاوز الحد المسموح مؤقتاً
    NETWORK,         // لا إنترنت / مهلة
    SERVER,          // ضغط أو عطل في الخادم
    BAD_REQUEST,     // رابط أو نموذج أو إعدادات خاطئة
    BAD_RESPONSE,    // رد غير مفهوم
    TRUNCATED,       // الرد انقطع بسبب حد التوكنز
    INVALID_OUTPUT,  // الكود المُرجَع غير صالح أو حذف ميزات
    NOT_CONFIGURED,  // الإعدادات ناقصة
    NEEDS_USER,      // مهمة لا تتم دون تدخل الإنسان
    UNKNOWN
}

class ApiException(
    val kind: ErrorKind,
    message: String,
    val httpCode: Int? = null
) : Exception(message)

interface AiClient {
    /** يرسل الطلب ويستقبل الرد بالبث (streaming) ويستدعي [onDelta] مع كل جزء نصي. */
    suspend fun complete(
        settings: ApiSettings,
        request: AiRequest,
        onDelta: (String) -> Unit = {}
    ): AiResponse
}
