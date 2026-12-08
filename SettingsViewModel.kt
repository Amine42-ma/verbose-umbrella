package com.amine.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amine.app.data.model.API_PRESETS
import com.amine.app.data.model.ApiFormat
import com.amine.app.data.model.ApiPreset
import com.amine.app.data.model.ApiSettings
import com.amine.app.data.model.CustomProvider
import com.amine.app.data.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsForm(
    val apiKey: String = "",
    val model: String = "",
    val endpoint: String = "",
    val format: ApiFormat = ApiFormat.ANTHROPIC,
    val maxTokens: String = "",
    /** true عندما يكون المستخدم على مزود مخصص (من اختياره) لا على إعداد جاهز. */
    val customMode: Boolean = false,
    /** اسم المزود المخصص؛ الفارغ يعني: استعمله الآن دون حفظه في القائمة. */
    val providerName: String = "",
    val loaded: Boolean = false,
    val modelError: String? = null,
    val endpointError: String? = null,
    val tokensError: String? = null
)

class SettingsViewModel(private val repo: SettingsRepository) : ViewModel() {

    private val _form = MutableStateFlow(SettingsForm())
    val form: StateFlow<SettingsForm> = _form.asStateFlow()

    /** المزودون المخصصون المحفوظون (تظهر أسماؤهم كأزرار بجانب Claude وGemini). */
    val customProviders: StateFlow<List<CustomProvider>> = repo.customProviders
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val events: SharedFlow<String> = _events.asSharedFlow()

    /** يُطلق بعد حفظ إعدادات فيها مفتاح، ليبدأ المساعد الصوتي تلقائياً. */
    private val _assistantReady = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val assistantReady: SharedFlow<Unit> = _assistantReady.asSharedFlow()

    init {
        viewModelScope.launch {
            val s = repo.current()
            val saved = repo.customProvidersNow()
            val endpoint = s.endpoint.trim()
            // هل الإعداد المحفوظ يطابق مزوداً مخصصاً محفوظاً؟ (نفضّل التطابق الكامل ثم الرابط والصيغة)
            val match = saved.firstOrNull {
                it.endpoint.trim() == endpoint && it.format == s.format.name &&
                    it.model == s.model && it.apiKey == s.apiKey
            } ?: saved.firstOrNull { it.endpoint.trim() == endpoint && it.format == s.format.name }
            val isPreset = API_PRESETS.any { it.endpoint == endpoint && it.format == s.format } ||
                ApiFormat.entries.any { it.defaultEndpoint == endpoint }
            _form.value = SettingsForm(
                apiKey = s.apiKey,
                model = s.model,
                endpoint = s.endpoint,
                format = s.format,
                maxTokens = s.maxTokens.toString(),
                customMode = match != null || !isPreset,
                providerName = match?.name.orEmpty(),
                loaded = true
            )
        }
    }

    fun onApiKey(value: String) = _form.update { it.copy(apiKey = value) }

    fun onModel(value: String) = _form.update { it.copy(model = value, modelError = null) }

    fun onEndpoint(value: String) = _form.update { it.copy(endpoint = value, endpointError = null) }

    fun onMaxTokens(value: String) =
        _form.update { it.copy(maxTokens = value.filter(Char::isDigit), tokensError = null) }

    fun onProviderName(value: String) = _form.update { it.copy(providerName = value.take(40)) }

    fun onPreset(preset: ApiPreset) = _form.update {
        it.copy(
            format = preset.format,
            endpoint = preset.endpoint,
            model = preset.model,
            // مفتاح المزود المخصص لا يجوز أن يُرسل بالخطأ إلى مزود آخر عند الرجوع لإعداد جاهز.
            apiKey = if (it.customMode) "" else it.apiKey,
            customMode = false,
            providerName = "",
            endpointError = null,
            modelError = null
        )
    }

    /** يبدأ إدخال مزود جديد من الصفر: الاسم والرابط والنموذج والمفتاح كلها يكتبها المستخدم بنفسه. */
    fun onNewCustom() {
        val saved = customProviders.value
        _form.update { cur ->
            val alreadyNew = cur.customMode &&
                saved.none { it.name.trim().equals(cur.providerName.trim(), ignoreCase = true) }
            if (alreadyNew) cur
            else cur.copy(
                customMode = true,
                providerName = "",
                format = ApiFormat.OPENAI,
                endpoint = "",
                model = "",
                apiKey = "",
                endpointError = null,
                modelError = null
            )
        }
    }

    /** يملأ كل الحقول من مزود مخصص محفوظ. */
    fun onPickCustom(p: CustomProvider) = _form.update {
        it.copy(
            customMode = true,
            providerName = p.name,
            format = runCatching { ApiFormat.valueOf(p.format) }.getOrDefault(ApiFormat.OPENAI),
            endpoint = p.endpoint,
            model = p.model,
            apiKey = p.apiKey,
            endpointError = null,
            modelError = null
        )
    }

    fun onFormat(format: ApiFormat) = _form.update { cur ->
        // في وضع المزود المخصص لا نغيّر الرابط الذي كتبه المستخدم أبداً.
        val usesDefaultEndpoint = !cur.customMode && (
            cur.endpoint.isBlank() ||
                ApiFormat.entries.any { it.defaultEndpoint == cur.endpoint.trim() }
            )
        cur.copy(
            format = format,
            endpoint = if (usesDefaultEndpoint) format.defaultEndpoint else cur.endpoint,
            endpointError = null
        )
    }

    /** يحذف المزود الحالي من القائمة فقط؛ الإعدادات الفعّالة وما كُتب في الحقول يبقيان كما هما. */
    fun deleteCurrentCustom() {
        val name = _form.value.providerName.trim()
        if (name.isEmpty()) return
        viewModelScope.launch {
            repo.deleteCustomProvider(name)
            _form.update { it.copy(providerName = "") }
            _events.emit("حُذف المزود «$name» من القائمة")
        }
    }

    fun save() {
        val f = _form.value
        val endpoint = f.endpoint.trim()
        val tokens = f.maxTokens.toIntOrNull()?.takeIf { it in 1_000..200_000 }

        val endpointError = if (endpoint.startsWith("https://") || endpoint.startsWith("http://")) null
        else "الرابط يجب أن يبدأ بـ https://"
        val modelError = if (f.model.isBlank()) "اكتب اسم النموذج" else null
        val tokensError = if (tokens == null) "أدخل رقماً بين 1000 و 200000" else null

        if (endpointError != null || modelError != null || tokens == null) {
            _form.update {
                it.copy(endpointError = endpointError, modelError = modelError, tokensError = tokensError)
            }
            return
        }

        val customName = f.providerName.trim().takeIf { f.customMode && it.isNotEmpty() }

        viewModelScope.launch {
            repo.save(
                ApiSettings(
                    apiKey = f.apiKey.trim(),
                    model = f.model.trim(),
                    endpoint = endpoint,
                    format = f.format,
                    maxTokens = tokens
                )
            )
            if (customName != null) {
                repo.saveCustomProvider(
                    CustomProvider(
                        name = customName,
                        format = f.format.name,
                        endpoint = endpoint,
                        model = f.model.trim(),
                        apiKey = f.apiKey.trim()
                    )
                )
            }
            val base = if (f.apiKey.isBlank()) "تم الحفظ — لكن المفتاح فارغ"
            else "تم الحفظ. أمين يبدأ الاستماع الآن، قل «يا أمين»"
            _events.emit(if (customName != null) "المزود «$customName»: $base" else base)
            if (f.apiKey.isNotBlank()) _assistantReady.emit(Unit)
        }
    }
}
