package com.amine.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amine.app.data.model.ApiFormat
import com.amine.app.data.model.ApiPreset
import com.amine.app.data.model.ApiSettings
import com.amine.app.data.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsForm(
    val apiKey: String = "",
    val model: String = "",
    val endpoint: String = "",
    val format: ApiFormat = ApiFormat.ANTHROPIC,
    val maxTokens: String = "",
    val loaded: Boolean = false,
    val modelError: String? = null,
    val endpointError: String? = null,
    val tokensError: String? = null
)

class SettingsViewModel(private val repo: SettingsRepository) : ViewModel() {

    private val _form = MutableStateFlow(SettingsForm())
    val form: StateFlow<SettingsForm> = _form.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val events: SharedFlow<String> = _events.asSharedFlow()

    /** يُطلق بعد حفظ إعدادات فيها مفتاح، ليبدأ المساعد الصوتي تلقائياً. */
    private val _assistantReady = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val assistantReady: SharedFlow<Unit> = _assistantReady.asSharedFlow()

    init {
        viewModelScope.launch {
            val s = repo.current()
            _form.value = SettingsForm(
                apiKey = s.apiKey,
                model = s.model,
                endpoint = s.endpoint,
                format = s.format,
                maxTokens = s.maxTokens.toString(),
                loaded = true
            )
        }
    }

    fun onApiKey(value: String) = _form.update { it.copy(apiKey = value) }

    fun onModel(value: String) = _form.update { it.copy(model = value, modelError = null) }

    fun onEndpoint(value: String) = _form.update { it.copy(endpoint = value, endpointError = null) }

    fun onMaxTokens(value: String) =
        _form.update { it.copy(maxTokens = value.filter(Char::isDigit), tokensError = null) }

    fun onPreset(preset: ApiPreset) = _form.update {
        it.copy(
            format = preset.format,
            endpoint = preset.endpoint,
            model = preset.model,
            endpointError = null,
            modelError = null
        )
    }

    fun onFormat(format: ApiFormat) = _form.update { cur ->
        val usesDefaultEndpoint = cur.endpoint.isBlank() ||
            ApiFormat.entries.any { it.defaultEndpoint == cur.endpoint.trim() }
        cur.copy(
            format = format,
            endpoint = if (usesDefaultEndpoint) format.defaultEndpoint else cur.endpoint,
            endpointError = null
        )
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
            _events.emit(
                if (f.apiKey.isBlank()) "تم الحفظ — لكن المفتاح فارغ"
                else "تم الحفظ. أمين يبدأ الاستماع الآن، قل «يا أمين»"
            )
            if (f.apiKey.isNotBlank()) _assistantReady.emit(Unit)
        }
    }
}
