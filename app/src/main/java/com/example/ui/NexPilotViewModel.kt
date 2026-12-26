package com.example.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.control.ControlStateHolder
import com.example.control.PermissionStatusHelper
import com.example.control.PermissionsSnapshot
import com.example.control.VoiceLoopState
import com.example.data.CommandHistoryStore
import com.example.data.UserPreferencesStore
import com.example.data.UserProfileRepository
import com.example.data.VoiceCommandRecord
import com.example.service.NexPilotControlService
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AppScreen {
    data object Splash : AppScreen
    data object Login : AppScreen
    data object Permissions : AppScreen
    data object StartCircle : AppScreen
    data object History : AppScreen
}

data class NexPilotUiState(
    val currentScreen: AppScreen = AppScreen.Splash,
    val permissions: PermissionsSnapshot = PermissionsSnapshot(),
    val isAuthLoading: Boolean = false,
    val authFeedback: String? = null,
    val isServiceActive: Boolean = false,
    val voiceLoopState: VoiceLoopState = VoiceLoopState.STOPPED,
    val isGuestMode: Boolean = false,
    val shouldRedirectHome: Boolean = false,
    val statusBanner: String? = null,
    val userEmail: String? = null,
    val userDisplayName: String? = null,
    val commandHistory: List<VoiceCommandRecord> = emptyList(),
)

class NexPilotViewModel @JvmOverloads constructor(
    application: Application,
    private val openedFromSettingsHandle: Boolean = false,
) : AndroidViewModel(application) {

    private val prefsStore = UserPreferencesStore(application)
    private val profileRepository = UserProfileRepository(application)

    private val _uiState = MutableStateFlow(
        NexPilotUiState(
            permissions = PermissionStatusHelper.readStatus(application),
            userEmail = Firebase.auth.currentUser?.email,
            userDisplayName = Firebase.auth.currentUser?.displayName,
        )
    )
    val uiState: StateFlow<NexPilotUiState> = _uiState.asStateFlow()

    private var openSettingsRequested = openedFromSettingsHandle
    private var openHistoryRequested = false

    init {
        viewModelScope.launch {
            ControlStateHolder.state.collect { runtime ->
                _uiState.update {
                    it.copy(
                        isServiceActive = runtime.isServiceActive,
                        voiceLoopState = runtime.voiceLoopState,
                    )
                }
            }
        }
        viewModelScope.launch {
            CommandHistoryStore.observeHistory(application).collect { records ->
                _uiState.update { it.copy(commandHistory = records) }
            }
        }
    }

    fun markOpenedForSettings(value: Boolean) {
        openSettingsRequested = value
        if (value && _uiState.value.currentScreen != AppScreen.Splash) {
            val isSignedInOrGuest = Firebase.auth.currentUser != null || _uiState.value.isGuestMode
            if (isSignedInOrGuest) {
                _uiState.update { it.copy(currentScreen = AppScreen.StartCircle, shouldRedirectHome = false) }
            }
        }
    }

    fun markOpenedForHistory(value: Boolean) {
        openHistoryRequested = value
        if (value && _uiState.value.currentScreen != AppScreen.Splash) {
            val isSignedInOrGuest = Firebase.auth.currentUser != null || _uiState.value.isGuestMode
            if (isSignedInOrGuest) {
                _uiState.update { it.copy(currentScreen = AppScreen.History, shouldRedirectHome = false) }
            }
        }
    }

    fun refreshPermissions(context: Context = getApplication()) {
        val snapshot = PermissionStatusHelper.readStatus(context)
        _uiState.update { it.copy(permissions = snapshot) }
    }

    fun onSplashFinished() {
        viewModelScope.launch {
            val user = Firebase.auth.currentUser
            val local = prefsStore.getSnapshot()
            // Live service state only; never reuse stale DataStore serviceActive or expired projection tokens
            val liveServiceActive = ControlStateHolder.state.value.isServiceActive
            if (!liveServiceActive && local.serviceActive) {
                prefsStore.setServiceActive(false)
            }
            val isGuest = local.guestMode
            refreshPermissions()

            when {
                user == null && !isGuest -> {
                    _uiState.update {
                        it.copy(
                            currentScreen = AppScreen.Login,
                            userEmail = null,
                            userDisplayName = null,
                            isGuestMode = false,
                        )
                    }
                }

                openHistoryRequested -> {
                    openHistoryRequested = false
                    _uiState.update {
                        it.copy(
                            currentScreen = AppScreen.History,
                            userEmail = user?.email,
                            userDisplayName = user?.displayName ?: if (isGuest) "Guest" else null,
                            isGuestMode = user == null && isGuest,
                        )
                    }
                }

                openSettingsRequested -> {
                    openSettingsRequested = false
                    _uiState.update {
                        it.copy(
                            currentScreen = AppScreen.StartCircle,
                            userEmail = user?.email,
                            userDisplayName = user?.displayName ?: if (isGuest) "Guest" else null,
                            isGuestMode = user == null && isGuest,
                        )
                    }
                }

                local.setupCompleted && liveServiceActive -> {
                    _uiState.update {
                        it.copy(
                            currentScreen = AppScreen.StartCircle,
                            shouldRedirectHome = true,
                            userEmail = user?.email,
                            userDisplayName = user?.displayName ?: if (isGuest) "Guest" else null,
                            isGuestMode = user == null && isGuest,
                        )
                    }
                }

                local.setupCompleted -> {
                    _uiState.update {
                        it.copy(
                            currentScreen = AppScreen.StartCircle,
                            userEmail = user?.email,
                            userDisplayName = user?.displayName ?: if (isGuest) "Guest" else null,
                            isGuestMode = user == null && isGuest,
                        )
                    }
                }

                else -> {
                    _uiState.update {
                        it.copy(
                            currentScreen = AppScreen.Permissions,
                            userEmail = user?.email,
                            userDisplayName = user?.displayName ?: if (isGuest) "Guest" else null,
                            isGuestMode = user == null && isGuest,
                        )
                    }
                }
            }
        }
    }

    fun setAuthLoading(loading: Boolean) {
        _uiState.update { it.copy(isAuthLoading = loading) }
    }

    fun setAuthFeedback(message: String?) {
        _uiState.update { it.copy(authFeedback = message) }
    }

    fun setStatusBanner(message: String?) {
        _uiState.update { it.copy(statusBanner = message) }
    }

    fun onGuestSignIn() {
        refreshPermissions()
        _uiState.update {
            it.copy(
                isAuthLoading = false,
                authFeedback = null,
                isGuestMode = true,
                userEmail = null,
                userDisplayName = "Guest",
                currentScreen = AppScreen.Permissions,
            )
        }
        viewModelScope.launch {
            prefsStore.setGuestMode(true)
        }
    }

    fun onGoogleAuthSuccess() {
        val user = Firebase.auth.currentUser ?: return
        refreshPermissions()
        _uiState.update {
            it.copy(
                isAuthLoading = false,
                authFeedback = null,
                isGuestMode = false,
                userEmail = user.email,
                userDisplayName = user.displayName,
                currentScreen = AppScreen.Permissions,
            )
        }
        viewModelScope.launch {
            prefsStore.setGuestMode(false)
            profileRepository.ensureProfileExists(
                displayName = user.displayName,
                email = user.email,
                defaultBridgeEnabled = false,
            )
        }
    }

    fun onPermissionsContinue() {
        _uiState.update { it.copy(currentScreen = AppScreen.StartCircle) }
        viewModelScope.launch {
            prefsStore.setSetupCompleted(true)
            if (Firebase.auth.currentUser != null) {
                profileRepository.updateSetupCompleted(true)
            }
        }
    }

    fun onProjectionStarted() {
        _uiState.update { it.copy(shouldRedirectHome = true, isServiceActive = true) }
        viewModelScope.launch {
            prefsStore.setSetupCompleted(true)
            prefsStore.setServiceActive(true)
            if (Firebase.auth.currentUser != null) {
                profileRepository.updateSetupCompleted(true)
            }
        }
    }

    fun onHomeRedirectConsumed() {
        _uiState.update { it.copy(shouldRedirectHome = false) }
    }

    fun onSwitchAccount(context: Context = getApplication()) {
        NexPilotControlService.stopService(context)
        _uiState.update {
            it.copy(
                currentScreen = AppScreen.Login,
                isGuestMode = false,
                authFeedback = null,
                statusBanner = null,
            )
        }
        viewModelScope.launch {
            prefsStore.setGuestMode(false)
        }
    }

    fun onSignedOutComplete(context: Context) {
        NexPilotControlService.stopService(context)
        viewModelScope.launch {
            prefsStore.clearOnSignOut()
        }
        _uiState.update {
            NexPilotUiState(
                currentScreen = AppScreen.Login,
                permissions = PermissionStatusHelper.readStatus(context),
            )
        }
    }

    fun openHistory() {
        _uiState.update { it.copy(currentScreen = AppScreen.History, shouldRedirectHome = false) }
    }

    fun closeHistory() {
        _uiState.update { it.copy(currentScreen = AppScreen.StartCircle) }
    }

    fun clearCommandHistory() {
        viewModelScope.launch {
            CommandHistoryStore.clearHistory(getApplication())
        }
    }

    fun navigateBack(): Boolean {
        return when (_uiState.value.currentScreen) {
            AppScreen.History -> {
                _uiState.update { it.copy(currentScreen = AppScreen.StartCircle) }
                true
            }

            AppScreen.Permissions -> {
                if (_uiState.value.isGuestMode) {
                    false
                } else {
                    _uiState.update { it.copy(currentScreen = AppScreen.Login) }
                    true
                }
            }

            AppScreen.StartCircle -> {
                if (_uiState.value.isServiceActive) {
                    _uiState.update { it.copy(shouldRedirectHome = true) }
                    true
                } else {
                    false
                }
            }

            else -> false
        }
    }
}
