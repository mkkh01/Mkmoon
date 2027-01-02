package com.mkkh01.livegametranslator.presentation.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack

import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mkkh01.livegametranslator.R
import com.mkkh01.livegametranslator.data.DiagnosticsSnapshot
import com.mkkh01.livegametranslator.presentation.theme.LgtError
import com.mkkh01.livegametranslator.presentation.theme.LgtMuted
import com.mkkh01.livegametranslator.presentation.theme.LgtPrimary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(viewModel: DiagnosticsViewModel, onBack: () -> Unit) {
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val selfTest by viewModel.selfTest.collectAsStateWithLifecycle()
    var showOcrPreview by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MetricsCard(snapshot)

            SelfTestCard(
                selfTest = selfTest,
                onRun = viewModel::runTranslationSelfTest,
            )

            OutlinedButton(onClick = { showOcrPreview = !showOcrPreview }) {
                Text(if (showOcrPreview) "إخفاء آخر نص مقروء" else "عرض آخر نص مقروء")
            }

            if (showOcrPreview) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "آخر نص قرأه OCR (محلي فقط)",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            snapshot.lastOcrPreview ?: "—",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LgtMuted,
                        )
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.diag_events),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (events.isEmpty()) {
                        Text(
                            stringResource(R.string.diag_empty),
                            color = LgtMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        events.takeLast(30).reversed().forEach { event ->
                            Text(event, style = MaterialTheme.typography.bodySmall, color = LgtMuted)
                        }
                    }
                    OutlinedButton(onClick = viewModel::copyBugReport) {
                    Text("نسخ تقرير المشكلة (أرسله للمطوّر)")
                }
                OutlinedButton(onClick = viewModel::copyFullLogs) {
                    Text(stringResource(R.string.copy_full_logs))
                }
                OutlinedButton(onClick = viewModel::clearEvents) {
                        Text(stringResource(R.string.diag_clear))
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricsCard(snapshot: DiagnosticsSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.session_status), style = MaterialTheme.typography.titleMedium)
                Text(snapshot.sessionStatus.name, color = LgtMuted)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            Metric(stringResource(R.string.diag_last_frame), snapshot.lastFrameAtMs?.toString() ?: "—")
            Metric(stringResource(R.string.diag_frames), snapshot.framesCaptured.toString())
            Metric(stringResource(R.string.diag_analyzed), snapshot.framesAnalyzed.toString())
            Metric(stringResource(R.string.diag_skipped), snapshot.framesSkipped.toString())
            Metric(stringResource(R.string.diag_regions), snapshot.changedRegions.toString())
            Metric(stringResource(R.string.diag_texts), snapshot.textsDetected.toString())
            Metric("نتائج OCR الخام", snapshot.rawOcrResults.toString())
            Metric("مرفوضة بالثقة", snapshot.ocrRejectedConfidence.toString())
            Metric("مرفوضة بالفلترة", snapshot.ocrRejectedLanguage.toString())
            Metric("مرفوضة لأنها لغة الهدف", snapshot.ocrRejectedTargetLanguage.toString())
            Metric("نصوص OCR المقبولة", snapshot.ocrAccepted.toString())
            Metric("ترجمة ذاتية مستبعدة", snapshot.selfCaptureFiltered.toString())
            Metric("مسارات نصية جديدة", snapshot.tracksCreated.toString())
            Metric("مسارات مستقرة", snapshot.tracksStable.toString())
            Metric(stringResource(R.string.diag_ocr_ms), "${snapshot.ocrAverageMs} ms")
            Metric("مسح كامل للشاشة", snapshot.fullScans.toString())
            Metric("معدل التحليل التكيّفي", "${snapshot.pacingIntervalMs} ms")
            Metric("تغيّر مشهد (صفحة/زووم)", snapshot.sceneChanges.toString())
            Metric("وضع المسح الحالي", snapshot.lastScanMode ?: "—")
            Metric("النموذج جاهز", if (snapshot.modelsReady) "نعم" else "لا")
            Metric(stringResource(R.string.diag_translate_ms), "${snapshot.translationAverageMs} ms")
            Metric("آخر ترجمة", "${snapshot.lastTranslationMs} ms")
            Metric(stringResource(R.string.diag_cache_hits), snapshot.cacheHits.toString())
            Metric(stringResource(R.string.diag_stale), snapshot.staleResultsDropped.toString())
            Metric(stringResource(R.string.diag_applied), snapshot.translationsApplied.toString())
            Metric("طلبات ترجمة", snapshot.translationsRequested.toString())
            Metric("نتائج ترجمة قديمة مرفوضة", snapshot.staleResultsDropped.toString())
            Metric("صناديق موضوعة", snapshot.overlayBoxesPlaced.toString())
            Metric("ترجمات ألغيت بسبب المشهد", snapshot.translationsCancelledByScene.toString())
            Metric("ترجمات معلّقة", snapshot.pendingTranslationTracks.toString())
            Metric("فشل ترجمة", snapshot.translationFailures.toString())
            if (snapshot.lastTranslationError != null) {
                Text(
                    "آخر فشل ترجمة (قد تنجح طلبات أخرى): ${snapshot.lastTranslationError}",
                    color = LgtError,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (snapshot.lastIncident != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Text(
                    "آخر حادثة/عطل مسجّل:",
                    color = LgtMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    snapshot.lastIncident,
                    color = LgtError,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (snapshot.lastError != null) {
                Text(snapshot.lastError, color = LgtError, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = LgtMuted)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SelfTestCard(
    selfTest: SelfTestUiState,
    onRun: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("اختبار محرك الترجمة", style = MaterialTheme.typography.titleMedium)
            Text(
                "يترجم جملة ثابتة عبر المحرك المختار فقط، دون التقاط شاشة أو OCR. " +
                    "إن نجح هنا وفشل في الجلسة فالخلل في الالتقاط/الـ OCR، والعكس صحيح.",
                style = MaterialTheme.typography.bodySmall,
                color = LgtMuted,
            )
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.oem_guidance_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    textFor(R.string.oem_guidance_1)
                    textFor(R.string.oem_guidance_2)
                    textFor(R.string.oem_guidance_3)
                    textFor(R.string.oem_guidance_4)
                }
            }
            Button(onClick = onRun, enabled = !selfTest.running) {
                Text(if (selfTest.running) "جارٍ الاختبار…" else "تشغيل الاختبار")
            }
            when (selfTest.success) {
                true -> Text(
                    "نجح — ${selfTest.detail}",
                    color = LgtPrimary,
                    style = MaterialTheme.typography.bodySmall,
                )

                false -> Text(
                    "فشل — ${selfTest.detail}",
                    color = LgtError,
                    style = MaterialTheme.typography.bodySmall,
                )

                null -> Unit
            }
        }
    }
}


@Composable
private fun textFor(@androidx.annotation.StringRes res: Int) {
    Text(
        stringResource(res),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
