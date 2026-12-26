package com.example

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.FirebaseAuthManager
import com.example.service.NexPilotControlService
import com.example.system.NexPilotTileService
import com.example.system.NexPilotWidgetProvider
import com.example.ui.AppScreen
import com.example.ui.NexPilotViewModel
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.PermissionsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.StartCircleScreen
import com.example.ui.screens.VoiceHistoryScreen
import com.example.ui.theme.NexPilotTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_SETTINGS = "extra_open_settings"
        const val EXTRA_OPEN_HISTORY = "extra_open_history"
        const val EXTRA_OPEN_PHOTO_PICKER = "extra_open_photo_picker"
    }

    private var activeViewModel: NexPilotViewModel? = null
    private val openPhotoPickerTrigger = androidx.compose.runtime.mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        enableEdgeToEdge()

        val openedFromSettings = intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true
        val openedFromHistory = intent?.getBooleanExtra(EXTRA_OPEN_HISTORY, false) == true
        openPhotoPickerTrigger.value = intent?.getBooleanExtra(EXTRA_OPEN_PHOTO_PICKER, false) == true

        setContent {
            NexPilotTheme {
                val viewModel: NexPilotViewModel = viewModel()
                activeViewModel = viewModel
                LaunchedEffect(openedFromSettings, openedFromHistory) {
                    if (openedFromHistory) {
                        viewModel.markOpenedForHistory(true)
                    } else if (openedFromSettings) {
                        viewModel.markOpenedForSettings(true)
                    }
                }
                NexPilotAppRoot(
                    viewModel = viewModel,
                    launchPhotoPickerOnStart = openPhotoPickerTrigger.value,
                    onPhotoPickerConsumed = { openPhotoPickerTrigger.value = false },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_HISTORY, false)) {
            activeViewModel?.markOpenedForHistory(true)
        } else if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            activeViewModel?.markOpenedForSettings(true)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_PHOTO_PICKER, false)) {
            openPhotoPickerTrigger.value = true
        }
    }
}

@Composable
private fun NexPilotAppRoot(
    viewModel: NexPilotViewModel,
    launchPhotoPickerOnStart: Boolean = false,
    onPhotoPickerConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    // Zero-permission Android Photo Picker (Play-Policy compliant for photos & videos)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
        if (uris.isNotEmpty()) {
            com.example.control.NexPilotFileWorkspace.lastPickedMediaUris = uris
            viewModel.setStatusBanner("Selected ${uris.size} media item(s) from gallery.")
        }
    }

    LaunchedEffect(launchPhotoPickerOnStart) {
        if (launchPhotoPickerOnStart) {
            onPhotoPickerConsumed()
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
            )
        }
    }

    // Re-check live Accessibility, Microphone, and Overlay permissions on resume
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Immediate redirect to phone Home Screen when started or reopened
    LaunchedEffect(uiState.shouldRedirectHome) {
        if (uiState.shouldRedirectHome) {
            viewModel.onHomeRedirectConsumed()
            redirectToHomeScreen(context)
        }
    }

    // Back navigation across custom state screens
    BackHandler(enabled = uiState.currentScreen != AppScreen.Splash && uiState.currentScreen != AppScreen.Login) {
        viewModel.navigateBack()
    }

    // Microphone runtime permission launcher
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshPermissions(context)
    }

    // Android 13+ notification permission launcher
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshPermissions(context)
    }

    // MediaProjection screen capture consent launcher
    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            NexPilotControlService.startWithProjection(context, result.resultCode, data)
            viewModel.onProjectionStarted()
        } else {
            viewModel.setStatusBanner(context.getString(R.string.msg_projection_denied))
        }
    }

    when (uiState.currentScreen) {
        AppScreen.Splash -> SplashScreen(
            onFinished = { viewModel.onSplashFinished() },
        )

        AppScreen.Login -> LoginScreen(
            isLoading = uiState.isAuthLoading,
            feedbackMessage = uiState.authFeedback,
            onEmailSignInSubmit = { email, password ->
                viewModel.setAuthLoading(true)
                viewModel.setAuthFeedback(null)
                scope.launch {
                    FirebaseAuthManager.signInWithEmail(email, password)
                        .onSuccess { viewModel.onGoogleAuthSuccess() }
                        .onFailure { err ->
                            viewModel.setAuthLoading(false)
                            viewModel.setAuthFeedback(err.message)
                        }
                }
            },
            onEmailSignUpSubmit = { email, password ->
                viewModel.setAuthLoading(true)
                viewModel.setAuthFeedback(null)
                scope.launch {
                    FirebaseAuthManager.signUpWithEmail(email, password)
                        .onSuccess { viewModel.onGoogleAuthSuccess() }
                        .onFailure { err ->
                            viewModel.setAuthLoading(false)
                            viewModel.setAuthFeedback(err.message)
                        }
                }
            },
            onGoogleSignInClick = {
                viewModel.setAuthLoading(true)
                viewModel.setAuthFeedback(null)
                FirebaseAuthManager.launchGoogleSignIn(
                    context = context,
                    credentialManager = credentialManager,
                    scope = scope,
                    onSuccess = { viewModel.onGoogleAuthSuccess() },
                    onCancelled = { viewModel.setAuthLoading(false) },
                    onError = { message ->
                        viewModel.setAuthLoading(false)
                        viewModel.setAuthFeedback(message)
                    },
                )
            },
            onAppleSignInClick = {
                viewModel.setAuthLoading(true)
                viewModel.setAuthFeedback(null)
                FirebaseAuthManager.launchAppleSignIn(
                    context = context,
                    notConfiguredMessage = context.getString(R.string.notice_apple_console),
                    onSuccess = { viewModel.onGoogleAuthSuccess() },
                    onCancelled = { viewModel.setAuthLoading(false) },
                    onError = { message ->
                        viewModel.setAuthLoading(false)
                        viewModel.setAuthFeedback(message)
                    },
                )
            },
            onGuestClick = { viewModel.onGuestSignIn() },
            onEmailActionMessage = { msg ->
                viewModel.setAuthFeedback(msg.ifBlank { null })
            },
        )

        AppScreen.Permissions -> PermissionsScreen(
            permissions = uiState.permissions,
            onRequestAccessibility = {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            },
            onRequestMicrophone = {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onRequestOverlay = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            },
            onRequestNotifications = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onContinueClick = {
                viewModel.onPermissionsContinue()
            },
        )

        AppScreen.StartCircle -> StartCircleScreen(
            isServiceActive = uiState.isServiceActive,
            historyCount = uiState.commandHistory.size,
            statusBanner = uiState.statusBanner,
            onBannerConsumed = { viewModel.setStatusBanner(null) },
            onStartCircleClick = {
                if (uiState.isServiceActive) {
                    NexPilotControlService.stopService(context)
                    return@StartCircleScreen
                }
                if (!Settings.canDrawOverlays(context)) {
                    viewModel.setStatusBanner(context.getString(R.string.msg_overlay_required))
                    return@StartCircleScreen
                }
                val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
            },
            onOpenHistoryClick = {
                viewModel.openHistory()
            },
            onAddWidgetClick = {
                requestPinNexPilotWidget(context) { msg -> viewModel.setStatusBanner(msg) }
            },
            onAddQuickSettingsClick = {
                requestAddQuickSettingsTile(context) { msg -> viewModel.setStatusBanner(msg) }
            },
            onSwitchAccountClick = {
                scope.launch {
                    FirebaseAuthManager.signOut(
                        credentialManager = credentialManager,
                        onSignedOut = { viewModel.onSignedOutComplete(context) },
                    )
                }
            },
            onSignOutClick = {
                scope.launch {
                    FirebaseAuthManager.signOut(
                        credentialManager = credentialManager,
                        onSignedOut = { viewModel.onSignedOutComplete(context) },
                    )
                }
            },
        )

        AppScreen.History -> VoiceHistoryScreen(
            records = uiState.commandHistory,
            isServiceActive = uiState.isServiceActive,
            onBackClick = { viewModel.closeHistory() },
            onClearHistory = { viewModel.clearCommandHistory() },
            onRerunCommand = { command ->
                NexPilotControlService.runCommand(context, command)
                redirectToHomeScreen(context)
            },
        )
    }
}

private fun redirectToHomeScreen(context: Context) {
    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK
    }
    context.startActivity(homeIntent)
}

private fun requestPinNexPilotWidget(context: Context, onMessage: (String) -> Unit) {
    val appWidgetManager = AppWidgetManager.getInstance(context)
    val provider = ComponentName(context, NexPilotWidgetProvider::class.java)
    if (appWidgetManager.isRequestPinAppWidgetSupported) {
        appWidgetManager.requestPinAppWidget(provider, null, null)
        onMessage(context.getString(R.string.msg_widget_requested))
    } else {
        onMessage(context.getString(R.string.msg_widget_pin_unsupported))
    }
}

private fun requestAddQuickSettingsTile(context: Context, onMessage: (String) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val statusBarManager = context.getSystemService(StatusBarManager::class.java)
        val component = ComponentName(context, NexPilotTileService::class.java)
        statusBarManager?.requestAddTileService(
            component,
            context.getString(R.string.qs_tile_label),
            Icon.createWithResource(context, R.drawable.ic_qs_nexpilot),
            context.mainExecutor,
        ) { resultCode ->
            when (resultCode) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                    onMessage(context.getString(R.string.msg_qs_added))

                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    onMessage(context.getString(R.string.msg_qs_already_added))

                else ->
                    onMessage(context.getString(R.string.msg_qs_add_manual))
            }
        }
    } else {
        onMessage(context.getString(R.string.msg_qs_add_manual))
    }
}
