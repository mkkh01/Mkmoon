package com.mkkh01.livegametranslator.presentation.home

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mkkh01.livegametranslator.R
import com.mkkh01.livegametranslator.core.model.SessionError
import com.mkkh01.livegametranslator.core.model.SessionStatus
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.presentation.theme.LgtMuted
import com.mkkh01.livegametranslator.presentation.theme.LgtPrimary
import com.mkkh01.livegametranslator.presentation.theme.LgtError
import com.mkkh01.livegametranslator.translation.Languages

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onRequestScreenCapture: () -> Unit,
) {
    val context = LocalContext.current
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val overlayGranted by viewModel.overlayPermissionGranted.collectAsStateWithLifecycle()

    var notificationGranted by remember { mutableStateOf(hasNotificationPermission(context)) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationGranted = granted }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionState()
                notificationGranted = hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.home_title)) },
                actions = {
                    IconButton(onClick = onOpenDiagnostics) {
                        Icon(Icons.Filled.Info, contentDescription = stringResource(R.string.diagnostics))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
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
            Text(
                text = stringResource(R.string.home_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = LgtMuted,
            )

            SessionCard(
                status = session.status,
                message = session.message,
                errorCode = session.errorCode?.name,
                overlayGranted = overlayGranted,
                onStart = {
                    if (overlayGranted) {
                        if (!notificationGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        onRequestScreenCapture()
                    }
                },
                onStop = viewModel::stopSession,
                onPause = viewModel::pauseSession,
                onResume = viewModel::resumeSession,
            )

            PermissionsCard(
                overlayGranted = overlayGranted,
                notificationGranted = notificationGranted,
                onGrantOverlay = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    )
                    runCatching { context.startActivity(intent) }
                },
                onGrantNotifications = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
            )

            LanguagesCard(
                settings = settings,
                onSourceSelected = viewModel::setSourceLanguage,
                onTargetSelected = viewModel::setTargetLanguage,
            )

            if (diagnostics.lastTranslationError != null || diagnostics.translationFailures > 0) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "تعذرت الترجمة — لا تُعرض أي ترجمة",
                            color = LgtError,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            diagnostics.lastTranslationError ?: "خطأ غير معروف",
                            color = LgtError,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "تأكد من تنزيل نموذج الترجمة من الإعدادات (مرة واحدة مع إنترنت)، " +
                                "ثم جرّب «اختبار محرك الترجمة» في شاشة التشخيص.",
                            color = LgtMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            LiveStatusCard(
                frames = diagnostics.framesCaptured,
                regions = diagnostics.changedRegions,
                texts = diagnostics.textsDetected,
                applied = diagnostics.translationsApplied,
                lastError = diagnostics.lastError,
            )
        }
    }
}

@Composable
private fun SessionCard(
    status: SessionStatus,
    message: String?,
    errorCode: String?,
    overlayGranted: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.session_status), style = MaterialTheme.typography.titleMedium)
                StatusChip(status)
            }

            when (status) {
                SessionStatus.RUNNING -> {
                    Text(
                        stringResource(R.string.notif_running_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = LgtMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onPause) { Text(stringResource(R.string.pause_session)) }
                        Button(onClick = onStop) {
                            Icon(Icons.Filled.Close, contentDescription = null)
                            Spacer(Modifier.height(0.dp))
                            Text("  " + stringResource(R.string.stop_session))
                        }
                    }
                }

                SessionStatus.PAUSED -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onResume) { Text(stringResource(R.string.resume_session)) }
                        OutlinedButton(onClick = onStop) { Text(stringResource(R.string.stop_session)) }
                    }
                }

                else -> {
                    if (!overlayGranted) {
                        Text(
                            stringResource(R.string.error_overlay_permission),
                            color = LgtError,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Button(
                        onClick = onStart,
                        enabled = overlayGranted,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Text(
                            "  " + if (errorCode == SessionError.PROJECTION_REAUTH_REQUIRED.name) {
                                stringResource(R.string.action_reauth_capture)
                            } else {
                                stringResource(R.string.start_session)
                            },
                        )
                    }
                    if (message != null) {
                        Text(message, color = LgtError, style = MaterialTheme.typography.bodySmall)
                    }
                    errorCode?.let { code ->
                        // The raw code is what makes a report actionable: it tells whether the
                        // system stopped the capture, the permission was refused, or the service
                        // failed to start.
                        Text(
                            "رمز الخطأ: $code",
                            color = LgtMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (status == SessionStatus.ERROR) {
                        Text(
                            "افتح «التشخيص» واضغط «نسخ تقرير المشكلة» وأرسله — فيه السبب الدقيق.",
                            color = LgtMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(status: SessionStatus) {
    val (label, color) = when (status) {
        SessionStatus.RUNNING -> stringResource(R.string.status_running) to LgtPrimary
        SessionStatus.PAUSED -> stringResource(R.string.status_paused) to Color(0xFFFFC857)
        SessionStatus.STARTING -> stringResource(R.string.status_starting) to Color(0xFF7FB2E5)
        SessionStatus.ERROR -> stringResource(R.string.status_error) to LgtError
        SessionStatus.IDLE -> stringResource(R.string.status_idle) to LgtMuted
    }
    Surface(color = color.copy(alpha = 0.18f), shape = RoundedCornerShape(50)) {
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PermissionsCard(
    overlayGranted: Boolean,
    notificationGranted: Boolean,
    onGrantOverlay: () -> Unit,
    onGrantNotifications: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.permissions_title), style = MaterialTheme.typography.titleMedium)
            PermissionRow(
                title = stringResource(R.string.permission_overlay),
                granted = overlayGranted,
                actionLabel = stringResource(R.string.permission_overlay_grant),
                onAction = onGrantOverlay,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionRow(
                    title = stringResource(R.string.permission_notifications),
                    granted = notificationGranted,
                    actionLabel = stringResource(R.string.grant),
                    onAction = onGrantNotifications,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            Text(
                stringResource(R.string.permission_capture),
                style = MaterialTheme.typography.bodySmall,
                color = LgtMuted,
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (granted) {
            Text(
                stringResource(R.string.permission_overlay_granted),
                color = LgtPrimary,
                style = MaterialTheme.typography.labelLarge,
            )
        } else {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun LanguagesCard(
    settings: TranslatorSettings,
    onSourceSelected: (String) -> Unit,
    onTargetSelected: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.languages_title), style = MaterialTheme.typography.titleMedium)
            LanguageSelector(
                label = stringResource(R.string.source_language),
                selectedCode = settings.sourceLanguage,
                options = Languages.sourceOptions().map { it.code to it.displayName },
                onSelected = onSourceSelected,
            )
            LanguageSelector(
                label = stringResource(R.string.target_language),
                selectedCode = settings.targetLanguage,
                options = Languages.targetOptions().map { it.code to it.displayName },
                onSelected = onTargetSelected,
            )
        }
    }
}

@Composable
private fun LanguageSelector(
    label: String,
    selectedCode: String,
    options: List<Pair<String, String>>,
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Box {
            OutlinedButton(onClick = { expanded = true }) { Text(Languages.displayName(selectedCode)) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (code, name) ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = {
                            expanded = false
                            onSelected(code)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveStatusCard(
    frames: Long,
    regions: Long,
    texts: Long,
    applied: Long,
    lastError: String?,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.live_status_title), style = MaterialTheme.typography.titleMedium)
            StatRow(stringResource(R.string.live_frames), frames.toString())
            StatRow(stringResource(R.string.live_regions), regions.toString())
            StatRow(stringResource(R.string.live_texts), texts.toString())
            StatRow(stringResource(R.string.diag_applied), applied.toString())
            if (lastError != null) {
                Text(lastError, color = LgtError, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = LgtMuted)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun hasNotificationPermission(context: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
