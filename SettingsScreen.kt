package com.amine.app.ui.settings

import com.amine.app.assistant.AssistantCard
import com.amine.app.service.BackgroundCard
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amine.app.data.model.API_PRESETS
import com.amine.app.data.model.ApiFormat
import com.amine.app.ui.common.LtrTextField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    val customs by viewModel.customProviders.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var autoStartTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { message -> snackbar.showSnackbar(message) }
    }
    LaunchedEffect(Unit) {
        viewModel.assistantReady.collect { autoStartTick++ }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("إعدادات الـ API") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("إعداد جاهز (يملأ الرابط والنموذج تلقائياً)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                API_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = !form.customMode && form.endpoint.trim() == preset.endpoint && form.format == preset.format,
                        onClick = { viewModel.onPreset(preset) },
                        label = { Text(preset.label) }
                    )
                }
            }

            Text("مزوّد مخصص (أي موقع تختاره أنت)", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                customs.forEach { p ->
                    FilterChip(
                        selected = form.customMode && form.providerName.trim().equals(p.name, ignoreCase = true),
                        onClick = { viewModel.onPickCustom(p) },
                        label = { Text(p.name) }
                    )
                }
                FilterChip(
                    selected = form.customMode &&
                        customs.none { it.name.equals(form.providerName.trim(), ignoreCase = true) },
                    onClick = viewModel::onNewCustom,
                    label = { Text("＋ مزود جديد") }
                )
            }

            if (form.customMode) {
                OutlinedTextField(
                    value = form.providerName,
                    onValueChange = viewModel::onProviderName,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("اسم المزود") },
                    singleLine = true,
                    supportingText = { Text("اكتب أي اسم لتجده في القائمة أعلاه. اتركه فارغاً لاستعماله دون حفظه.") }
                )
            }

            Text("نوع المزود", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ApiFormat.entries.forEach { format ->
                    FilterChip(
                        selected = form.format == format,
                        onClick = { viewModel.onFormat(format) },
                        label = { Text(format.label) }
                    )
                }
            }

            LtrTextField(
                value = form.apiKey,
                onValueChange = viewModel::onApiKey,
                label = "مفتاح API",
                secret = true,
                hint = "يمكنك تغييره في أي وقت عند انتهاء الرصيد، ثم المتابعة من نفس الخطوة."
            )

            LtrTextField(
                value = form.model,
                onValueChange = viewModel::onModel,
                label = "اسم النموذج (Model)",
                error = form.modelError
            )

            LtrTextField(
                value = form.endpoint,
                onValueChange = viewModel::onEndpoint,
                label = "رابط الـ API (Endpoint)",
                keyboardType = KeyboardType.Uri,
                error = form.endpointError,
                hint = if (form.customMode) "الرابط الكامل الذي يعطيك إياه موقعك، مثل https://example.com/v1/chat/completions" else null
            )

            LtrTextField(
                value = form.maxTokens,
                onValueChange = viewModel::onMaxTokens,
                label = "الحد الأقصى للتوكنز في الرد",
                keyboardType = KeyboardType.Number,
                error = form.tokensError,
                hint = "كلما كبر المشروع احتجت قيمة أكبر. تأكد أن نموذجك يدعمها."
            )

            Button(onClick = viewModel::save, modifier = Modifier.fillMaxWidth()) {
                Text("حفظ الإعدادات")
            }

            if (form.customMode && customs.any { it.name.equals(form.providerName.trim(), ignoreCase = true) }) {
                OutlinedButton(onClick = viewModel::deleteCurrentCustom, modifier = Modifier.fillMaxWidth()) {
                    Text("حذف هذا المزود من القائمة")
                }
            }

            Text(
                "تُحفظ الإعدادات ومفتاح الـ API على جهازك فقط، ولا يُرسل المفتاح إلا إلى الرابط الذي تحدده هنا.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AssistantCard(autoStartTick)

            BackgroundCard()
        }
    }
}
