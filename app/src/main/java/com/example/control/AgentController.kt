package com.example.control

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.MainActivity
import com.example.data.AgentAction
import com.example.data.AgentDecisionOutcome
import com.example.data.AgentStepRequest
import com.example.data.BackendError
import com.example.data.BackendErrorCode
import com.example.data.BackendHealthResult
import com.example.data.CommandHistoryStore
import com.example.data.CommandOutcomeStatus
import com.example.data.SupabaseAgentClient
import com.example.data.TtsSegmentRequest
import com.example.service.NexPilotAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

enum class CommandExecutionState {
    IDLE,
    LISTENING,
    COMMAND_RECEIVED,
    UNDERSTANDING,
    PROCESSING,
    EXECUTING,
    VERIFYING,
    COMPLETED,
    FAILED,
}

sealed interface AgentRunStatus {
    data object Idle : AgentRunStatus
    data class Running(val step: Int, val message: String) : AgentRunStatus
    data class AwaitingConfirmation(val prompt: String) : AgentRunStatus
    data class Completed(val summary: String) : AgentRunStatus
}

data class AgentControllerState(
    val status: AgentRunStatus = AgentRunStatus.Idle,
    val commandState: CommandExecutionState = CommandExecutionState.IDLE,
    val activeCommandId: String? = null,
    val activeGoal: String = "",
    val recentSteps: List<String> = emptyList(),
)

/**
 * Orchestrates NexPilot Mobile's hands-free control loop:
 * 1. Fast Path (<50ms, zero network): [FastLocalCommandRouter] executes open/close app,
 *    Play Store pre-checks, navigation, Photo Picker, scroll, and editor gestures instantly.
 * 2. AI Path: Multi-step workflows route over HTTPS via [SupabaseAgentClient] with
 *    installedApps, device dimensions, node_id, real Accessibility execution verification,
 *    and [MediaProjection] screenshots when the UI tree is sparse/unchanged.
 * 3. Safety: [SensitiveActionGuard] binds approvals to exact `(package, recipient, message)`
 *    and blocks automation on password/OTP screens.
 * 4. Persistence & Voice: Every instruction + verified step logs to [CommandHistoryStore],
 *    and [onCycleCompleted] resumes hands-free listening only after TTS completes.
 */
class AgentController(
    private val scope: CoroutineScope,
    private val context: Context? = null,
    private val agentClient: SupabaseAgentClient = SupabaseAgentClient(),
    private val voiceManager: NexPilotVoiceManager? = null,
    private val screenshotProvider: (suspend () -> String?)? = null,
    private val onCycleCompleted: (() -> Unit)? = null,
) {

    private data class PendingConfirmation(
        val commandId: String,
        val recordId: String?,
        val goal: String,
        val recentSteps: MutableList<String>,
        val prompt: String,
        val bindingKey: String,
        val launchPackageOnApprove: String? = null,
        val appLabelOnApprove: String? = null,
    )

    private val _state = MutableStateFlow(AgentControllerState())
    val state: StateFlow<AgentControllerState> = _state.asStateFlow()

    private val commandLock = Any()
    private val completedCommandIds = LinkedHashSet<String>()
    internal val executionGuard = ActionExecutionGuard(context)
    private var loopJob: Job? = null
    private var lastTreeFingerprint: Int = 0
    private var pendingConfirmation: PendingConfirmation? = null
    private var activeRecordId: String? = null
    private var activeCommandId: String? = null
    private var activeRecognitionSessionId: Long = 0L
    private val approvedBindingKeys = mutableSetOf<String>()
    private var lastTypedText: String? = null
    private var activeLang: SupportedLang = SupportedLang.EN
    private var goalGeneration: Long = 0L
    private val screenContext = ScreenContextTracker()

    fun screenContextSnapshot(): ScreenContextSnapshot = screenContext.getSnapshot()

    fun getConversationLanguage(): SupportedLang = screenContext.getSnapshot().conversationLang

    fun isBusy(): Boolean = synchronized(commandLock) {
        activeCommandId != null && _state.value.commandState in setOf(
            CommandExecutionState.COMMAND_RECEIVED,
            CommandExecutionState.UNDERSTANDING,
            CommandExecutionState.PROCESSING,
            CommandExecutionState.EXECUTING,
            CommandExecutionState.VERIFYING,
        )
    }

    fun markListening() {
        synchronized(commandLock) {
            if (activeCommandId != null) return
        }
        _state.update { it.copy(commandState = CommandExecutionState.LISTENING) }
    }

    /** Synthesizes Chirp 3 HD Charon audio server-side via the authenticated Supabase client. */
    suspend fun synthesizeSpeech(segments: List<TtsSegmentRequest>) = agentClient.synthesizeSpeech(segments)

    /** Runs an authenticated health check without consuming daily user action quota. */
    suspend fun checkBackendHealth(probeProvider: Boolean = false): BackendHealthResult =
        agentClient.checkHealth(probeProvider = probeProvider)

    fun startGoal(
        userGoal: String,
        forceReplace: Boolean = false,
        recognitionSessionId: Long = 0L,
    ): String? {
        val cleanedGoal = userGoal.trim()
        if (cleanedGoal.isEmpty()) {
            if (!isBusy()) onCycleCompleted?.invoke()
            return null
        }

        // Reject duplicate delivery from the same SpeechRecognizer session.
        if (!forceReplace && !executionGuard.tryAcceptRecognitionSession(recognitionSessionId)) {
            return null
        }

        val commandId: String
        val needsStop: Boolean
        synchronized(commandLock) {
            if (!forceReplace && isBusyLocked()) {
                return null
            }
            needsStop = activeCommandId != null || loopJob?.isActive == true
            commandId = UUID.randomUUID().toString()
        }

        if (needsStop) {
            stop()
        }
        val thisGeneration: Long
        synchronized(commandLock) {
            thisGeneration = ++goalGeneration
            activeCommandId = commandId
            activeRecognitionSessionId = recognitionSessionId
        }
        NexPilotAccessibilityService.instance?.beginCommand(commandId)
        lastTreeFingerprint = 0
        pendingConfirmation = null
        approvedBindingKeys.clear()
        lastTypedText = null
        ControlStateHolder.setAwaitingConfirmPrompt(null)
        ControlStateHolder.setVoiceLoopState(VoiceLoopState.EXECUTING)

        executionGuard.recordState(
            CommandExecutionRecord(
                commandId = commandId,
                recognitionSessionId = recognitionSessionId,
                actionId = "$commandId:init",
                state = CommandExecutionState.COMMAND_RECEIVED,
                stepIndex = 0,
                actionStatus = ActionExecutionStatus.PENDING,
            )
        )

        _state.value = AgentControllerState(
            status = AgentRunStatus.Running(step = 0, message = "On it..."),
            commandState = CommandExecutionState.COMMAND_RECEIVED,
            activeCommandId = commandId,
            activeGoal = cleanedGoal,
            recentSteps = emptyList(),
        )

        loopJob = scope.launch {
            if (!isActiveCommand(commandId, thisGeneration)) return@launch
            _state.update { it.copy(commandState = CommandExecutionState.UNDERSTANDING) }
            executionGuard.recordState(
                CommandExecutionRecord(
                    commandId = commandId,
                    recognitionSessionId = recognitionSessionId,
                    actionId = "$commandId:understand",
                    state = CommandExecutionState.UNDERSTANDING,
                    stepIndex = 0,
                    actionStatus = ActionExecutionStatus.STARTED,
                )
            )
            activeLang = SpeechLanguageManager.detectLanguage(
                cleanedGoal,
                screenContext.getSnapshot().conversationLang,
            )
            screenContext.updateLanguage(activeLang)

            val currentPkg = NexPilotAccessibilityService.instance?.currentForegroundPackage()
                ?.takeIf { it.isNotBlank() }
                ?: screenContext.getSnapshot().currentPackage
            val fastCmd = FastLocalCommandRouter.parse(cleanedGoal, context)
            val smartCmd = SmartCommandParser.parse(cleanedGoal, currentPkg)
            val shouldHandleSmartLocally = smartCmd != null && (
                fastCmd == null ||
                    (fastCmd is FastLocalCommand.OpenApp && fastCmd.followUpGoal != null && smartCmd is SmartScreenCommand.SearchMedia)
                )
            val isPureFast = shouldHandleSmartLocally || (
                fastCmd != null &&
                    fastCmd !is FastLocalCommand.InstallApp &&
                    (fastCmd !is FastLocalCommand.OpenApp || fastCmd.followUpGoal == null)
                )

            val recordId = CommandHistoryStore.startRecord(
                context = context,
                commandText = cleanedGoal,
                isFastPath = isPureFast,
            )
            activeRecordId = recordId

            try {
                if (!isActiveCommand(commandId, thisGeneration)) return@launch
                _state.update { it.copy(commandState = CommandExecutionState.EXECUTING) }
                if (shouldHandleSmartLocally && smartCmd != null) {
                    executeSmartScreenCommand(smartCmd, recordId, commandId, thisGeneration)
                    return@launch
                }

                if (fastCmd != null) {
                    val followUp = executeFastCommand(fastCmd, recordId, commandId, thisGeneration)
                    if (followUp.isNullOrBlank()) {
                        return@launch
                    }
                    if (!isActiveCommand(commandId, thisGeneration)) return@launch
                    CommandHistoryStore.updateRecord(
                        context = context,
                        recordId = recordId,
                        isFastPath = false,
                    )
                    delay(APP_LAUNCH_SETTLE_MS)
                    if (!isActiveCommand(commandId, thisGeneration)) return@launch
                    val carriedPkg = when (fastCmd) {
                        is FastLocalCommand.OpenApp -> fastCmd.packageName
                        is FastLocalCommand.InstallApp -> "com.android.vending"
                        else -> ""
                    }
                    val carried = if (carriedPkg.isNotEmpty()) {
                        mutableListOf("open_app($carriedPkg ok)")
                    } else {
                        mutableListOf()
                    }
                    runCloudAgentLoop(
                        goal = followUp,
                        recordId = recordId,
                        initialRecent = carried,
                        commandId = commandId,
                        generation = thisGeneration,
                    )
                    return@launch
                }

                runCloudAgentLoop(
                    goal = cleanedGoal,
                    recordId = recordId,
                    commandId = commandId,
                    generation = thisGeneration,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isActiveCommand(commandId, thisGeneration)) return@launch
                ControlStateHolder.dispatchErrorVisual()
                finishAndResumeListening(
                    message = SpeechLanguageManager.serverError(activeLang, statusCode = null),
                    recordId = recordId,
                    status = CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = thisGeneration,
                )
            }
        }
        return commandId
    }

    private fun isBusyLocked(): Boolean {
        val currentId = activeCommandId ?: return false
        if (completedCommandIds.contains(currentId)) return false
        return _state.value.commandState in setOf(
            CommandExecutionState.COMMAND_RECEIVED,
            CommandExecutionState.UNDERSTANDING,
            CommandExecutionState.PROCESSING,
            CommandExecutionState.EXECUTING,
            CommandExecutionState.VERIFYING,
        )
    }

    private fun isActiveCommand(commandId: String?, generation: Long): Boolean =
        synchronized(commandLock) {
            commandId != null &&
                generation == goalGeneration &&
                activeCommandId == commandId &&
                !completedCommandIds.contains(commandId)
        }

    fun confirmPendingAction(approved: Boolean) {
        val pending = pendingConfirmation ?: return
        pendingConfirmation = null
        ControlStateHolder.setAwaitingConfirmPrompt(null)

        val thisGeneration: Long
        val resumedCommandId = UUID.randomUUID().toString()
        synchronized(commandLock) {
            thisGeneration = ++goalGeneration
            activeCommandId = resumedCommandId
        }
        NexPilotAccessibilityService.instance?.beginCommand(resumedCommandId)

        if (!approved) {
            scope.launch {
                finishAndResumeListening(
                    message = SpeechLanguageManager.cancelled(activeLang),
                    recordId = pending.recordId,
                    status = CommandOutcomeStatus.CANCELLED,
                    commandId = resumedCommandId,
                    generation = thisGeneration,
                )
            }
            return
        }

        // Handle "app already installed — open it?" shortcut
        if (!pending.launchPackageOnApprove.isNullOrBlank()) {
            scope.launch {
                val opened = openAppFast(pending.launchPackageOnApprove, pending.appLabelOnApprove)
                val label = pending.appLabelOnApprove ?: pending.launchPackageOnApprove
                val msg = if (opened) "Opened $label. Anything else?" else "Could not open $label."
                finishAndResumeListening(
                    message = msg,
                    recordId = pending.recordId,
                    status = if (opened) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId = resumedCommandId,
                    generation = thisGeneration,
                )
            }
            return
        }

        approvedBindingKeys.add(pending.bindingKey)
        val approvalStep = "user_approved: ${pending.prompt.take(100)}"
        pending.recentSteps.add(approvalStep)
        ControlStateHolder.setVoiceLoopState(VoiceLoopState.EXECUTING)
        _state.value = AgentControllerState(
            status = AgentRunStatus.Running(step = pending.recentSteps.size, message = "Continuing..."),
            commandState = CommandExecutionState.EXECUTING,
            activeCommandId = resumedCommandId,
            activeGoal = pending.goal,
            recentSteps = pending.recentSteps.toList(),
        )

        loopJob = scope.launch {
            pending.recordId?.let { CommandHistoryStore.appendStep(context, it, approvalStep) }
            try {
                runCloudAgentLoop(
                    goal = pending.goal,
                    recordId = pending.recordId,
                    initialRecent = pending.recentSteps,
                    commandId = resumedCommandId,
                    generation = thisGeneration,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isActiveCommand(resumedCommandId, thisGeneration)) return@launch
                ControlStateHolder.dispatchErrorVisual()
                finishAndResumeListening(
                    message = "Action stopped. Anything else?",
                    recordId = pending.recordId,
                    status = CommandOutcomeStatus.FAILED,
                    commandId = resumedCommandId,
                    generation = thisGeneration,
                )
            }
        }
    }

    private suspend fun executeFastCommand(
        cmd: FastLocalCommand,
        recordId: String?,
        commandId: String,
        generation: Long,
    ): String? {
        val a11y = NexPilotAccessibilityService.instance
        val dm = context?.resources?.displayMetrics
        val w = dm?.widthPixels?.toFloat() ?: 1080f
        val h = dm?.heightPixels?.toFloat() ?: 2400f
        val cx = w / 2f
        val cy = h / 2f

        return when (cmd) {
            is FastLocalCommand.OpenApp -> {
                val launchOutcome = launchAppOutcome(cmd.packageName, cmd.appLabel)
                val opened = launchOutcome is AppLaunchOutcome.Launched
                recordId?.let {
                    val outcomeTag = when (launchOutcome) {
                        is AppLaunchOutcome.Launched -> "ok"
                        is AppLaunchOutcome.InstalledButNotLaunchable -> "installed_not_launchable:${launchOutcome.reason}"
                        is AppLaunchOutcome.NotInstalled -> "not_installed"
                        is AppLaunchOutcome.UnknownOrUnverified -> "unknown:${launchOutcome.reason}"
                    }
                    CommandHistoryStore.appendStep(context, it, "open_app(${cmd.appLabel}: $outcomeTag)")
                }
                when (launchOutcome) {
                    is AppLaunchOutcome.Launched -> {
                        val launchedLabel = launchOutcome.appInfo.displayName.ifBlank { cmd.appLabel }
                        screenContext.updateAfterAction(
                            currentPackage = launchOutcome.appInfo.packageName,
                            screenState = ScreenState.APP_HOME,
                            lastCompletedAction = "open_app($launchedLabel)",
                            clearSearchQuery = true,
                            clearSelectedItem = true,
                            conversationLang = activeLang,
                        )
                        if (cmd.followUpGoal == null) {
                            finishAndResumeListening(
                                SpeechLanguageManager.openedApp(activeLang, launchedLabel),
                                recordId,
                                commandId = commandId,
                                generation = generation,
                            )
                        } else if (executionGuard.tryMarkProgressSpoken(commandId, "opening_app:${launchOutcome.appInfo.packageName}")) {
                            ControlStateHolder.updateLastAction(SpeechLanguageManager.openingApp(activeLang, launchedLabel))
                            voiceManager?.speak(SpeechLanguageManager.openingApp(activeLang, launchedLabel))
                        }
                        cmd.followUpGoal
                    }

                    is AppLaunchOutcome.InstalledButNotLaunchable -> {
                        // NEVER open Play Store or claim missing when package IS installed!
                        finishAndResumeListening(
                            SpeechLanguageManager.appInstalledCannotLaunch(activeLang, cmd.appLabel),
                            recordId,
                            status = CommandOutcomeStatus.FAILED,
                            commandId = commandId,
                            generation = generation,
                        )
                        null
                    }

                    is AppLaunchOutcome.UnknownOrUnverified -> {
                        // NEVER open Play Store when installation status is unverified!
                        finishAndResumeListening(
                            SpeechLanguageManager.appStatusUnknown(activeLang, cmd.appLabel),
                            recordId,
                            status = CommandOutcomeStatus.FAILED,
                            commandId = commandId,
                            generation = generation,
                        )
                        null
                    }

                    is AppLaunchOutcome.NotInstalled -> {
                        val ctx = context
                        val verifiedMissing = ctx != null &&
                            PlayStoreInstaller.checkInstallStatus(ctx, cmd.packageName) == AppInstallStatus.NOT_INSTALLED
                        if (!verifiedMissing) {
                            finishAndResumeListening(
                                SpeechLanguageManager.appStatusUnknown(activeLang, cmd.appLabel),
                                recordId,
                                status = CommandOutcomeStatus.FAILED,
                                commandId = commandId,
                                generation = generation,
                            )
                            null
                        } else {
                            val openedStore = PlayStoreInstaller.openListingOrSearch(ctx, cmd.appLabel)
                            if (openedStore) {
                                recordId?.let {
                                    CommandHistoryStore.appendStep(context, it, "open_play_store(${cmd.packageName})")
                                }
                            }
                            val msg = if (openedStore) {
                                SpeechLanguageManager.notInstalledOpeningStore(activeLang, cmd.appLabel)
                            } else {
                                "${cmd.appLabel} isn't installed."
                            }
                            finishAndResumeListening(
                                msg,
                                recordId,
                                status = if (openedStore) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                                commandId = commandId,
                                generation = generation,
                            )
                            null
                        }
                    }
                }
            }

            is FastLocalCommand.InstallApp -> {
                val ctx = context
                val official = PlayStoreInstaller.resolveKnownOfficialApp(cmd.targetAppName)
                val resolution = ctx?.let {
                    if (official != null) {
                        InstalledAppsHelper.inspectPackage(it, official.second, fallbackLabel = official.first)
                    } else {
                        InstalledAppsHelper.resolveAppStatus(it, cmd.targetAppName)
                    }
                }
                when (resolution?.status) {
                    AppInstallStatus.INSTALLED -> {
                        val existing = resolution.appInfo ?: InstalledAppInfo(
                            displayName = official?.first ?: cmd.targetAppName,
                            lowercaseName = cmd.targetAppName.lowercase(),
                            packageName = resolution.packageName.orEmpty(),
                        )
                        val launched = launchAppOutcome(existing.packageName, existing.displayName)
                        recordId?.let {
                            CommandHistoryStore.appendStep(context, it, "already_installed_launch(${existing.packageName}: ${launched is AppLaunchOutcome.Launched})")
                        }
                        finishAndResumeListening(
                            message = if (launched is AppLaunchOutcome.Launched) {
                                SpeechLanguageManager.openedApp(activeLang, existing.displayName)
                            } else {
                                SpeechLanguageManager.appInstalledCannotLaunch(activeLang, existing.displayName)
                            },
                            recordId = recordId,
                            status = if (launched is AppLaunchOutcome.Launched) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                            commandId = commandId,
                            generation = generation,
                        )
                        null
                    }

                    AppInstallStatus.UNKNOWN_OR_UNVERIFIED -> {
                        // Do NOT open Play Store when installation status cannot be verified.
                        recordId?.let {
                            CommandHistoryStore.appendStep(context, it, "install_skipped_unknown(${cmd.targetAppName}: ${resolution.diagnostic})")
                        }
                        finishAndResumeListening(
                            message = SpeechLanguageManager.appStatusUnknown(activeLang, official?.first ?: cmd.targetAppName),
                            recordId = recordId,
                            status = CommandOutcomeStatus.FAILED,
                            commandId = commandId,
                            generation = generation,
                        )
                        null
                    }

                    AppInstallStatus.NOT_INSTALLED, null -> {
                        val storeOpened = ctx != null && PlayStoreInstaller.openListingOrSearch(ctx, cmd.targetAppName)
                        recordId?.let {
                            CommandHistoryStore.appendStep(
                                context,
                                it,
                                "play_store_listing(${cmd.targetAppName}: ${if (storeOpened) "ok" else "failed"})",
                            )
                        }
                        if (!storeOpened || ctx == null) {
                            finishAndResumeListening(
                                "Play Store couldn't be opened on this device.",
                                recordId,
                                status = CommandOutcomeStatus.FAILED,
                                commandId = commandId,
                                generation = generation,
                            )
                            null
                        } else {
                            if (executionGuard.tryMarkProgressSpoken(commandId, "install_pending:${official?.second ?: cmd.targetAppName}")) {
                                val pendingMsg = SpeechLanguageManager.installPendingStore(activeLang, official?.first ?: cmd.targetAppName)
                                ControlStateHolder.updateLastAction(pendingMsg)
                                voiceManager?.speak(pendingMsg)
                            }
                            val installedNow = PlayStoreInstaller.awaitInstalledPackage(
                                context = ctx,
                                appQuery = cmd.targetAppName,
                                targetPackage = official?.second,
                                timeoutMs = 75_000L,
                                pollIntervalMs = 2_500L,
                                isStillActive = { isActiveCommand(commandId, generation) },
                            )
                            if (installedNow != null && isActiveCommand(commandId, generation)) {
                                val launched = openAppFast(installedNow.packageName, installedNow.displayName)
                                recordId?.let {
                                    CommandHistoryStore.appendStep(
                                        context,
                                        it,
                                        "install_verified(${installedNow.packageName}, launched=$launched)",
                                    )
                                }
                                finishAndResumeListening(
                                    message = if (launched) {
                                        SpeechLanguageManager.installVerifiedLaunched(activeLang, installedNow.displayName)
                                    } else {
                                        "${installedNow.displayName} installed."
                                    },
                                    recordId = recordId,
                                    status = CommandOutcomeStatus.COMPLETED,
                                    commandId = commandId,
                                    generation = generation,
                                )
                            } else if (isActiveCommand(commandId, generation)) {
                                finishAndResumeListening(
                                    message = SpeechLanguageManager.installNotCompleted(activeLang, official?.first ?: cmd.targetAppName),
                                    recordId = recordId,
                                    status = CommandOutcomeStatus.FAILED,
                                    commandId = commandId,
                                    generation = generation,
                                )
                            }
                            null
                        }
                    }
                }
            }

            is FastLocalCommand.LoginAssist -> {
                handleLoginAssistAction(cmd, recordId, commandId, generation)
                null
            }

            is FastLocalCommand.VnEditWorkflow -> {
                handleVnEditWorkflowAction(cmd, recordId, commandId, generation)
                null
            }

            is FastLocalCommand.ChromeNewTab -> {
                handleChromeNewTabAction(cmd, recordId, commandId, generation)
                null
            }

            is FastLocalCommand.MapsSearch -> {
                val ctx = context
                val ok = ctx != null && if (cmd.startNavigation) {
                    MapsAutomation.startNavigation(ctx, cmd.query)
                } else {
                    MapsAutomation.openSearch(ctx, cmd.query)
                }
                recordId?.let { CommandHistoryStore.appendStep(context, it, "maps_search(${cmd.query}: ${if (ok) "ok" else "failed"})") }
                finishAndResumeListening(
                    if (ok) SpeechLanguageManager.mapsOpened(activeLang, cmd.query, cmd.startNavigation) else "Could not open Google Maps.",
                    recordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                )
                null
            }

            is FastLocalCommand.CallContact -> {
                handleCallContactAction(cmd.recipient, recordId)
                null
            }

            is FastLocalCommand.SmsCompose -> {
                handleSmsComposeAction(cmd.recipient, cmd.messageText, recordId)
                null
            }

            is FastLocalCommand.GmailCompose -> {
                handleGmailComposeAction(cmd.recipient, "", cmd.messageText, recordId)
                null
            }

            is FastLocalCommand.PhotoAdjust -> {
                handlePhotoEditAction(cmd.options, recordId)
                null
            }

            is FastLocalCommand.VideoTrimEdit -> {
                handleVideoEditAction(
                    trimStartMs = cmd.trimStartMs,
                    trimEndMs = null,
                    removeAudio = cmd.removeAudio,
                    rotationDegrees = 0f,
                    targetHeightPx = cmd.targetHeightPx,
                    recordId = recordId,
                )
                null
            }

            FastLocalCommand.CheckDownloads -> {
                val ctx = context
                val opened = ctx != null && NexPilotFileWorkspace.openDownloadsViewer(ctx)
                recordId?.let { CommandHistoryStore.appendStep(context, it, "check_downloads(${if (opened) "ok" else "failed"})") }
                if (ctx != null && opened) {
                    val files = NexPilotFileWorkspace.listRecentFiles(ctx, limit = 10)
                    val msg = if (files.isEmpty()) {
                        "Downloads is open. Anything else?"
                    } else {
                        "Found ${files.size} file(s) in Downloads."
                    }
                    finishAndResumeListening(msg, recordId)
                } else {
                    finishAndResumeListening(
                        "Unable to open Downloads viewer.",
                        recordId,
                        status = CommandOutcomeStatus.FAILED,
                    )
                }
                null
            }

            is FastLocalCommand.CreateFile -> {
                val ctx = context
                if (ctx != null) {
                    val res = if (cmd.isSrt) {
                        NexPilotFileWorkspace.createSrtSubtitleFile(
                            ctx,
                            cmd.title,
                            listOf("Welcome", "Edited with NexPilot Mobile"),
                        )
                    } else {
                        NexPilotFileWorkspace.createTextFile(
                            ctx,
                            cmd.title,
                            "Created by NexPilot Mobile\n",
                        )
                    }
                    val entry = res.getOrNull()
                    recordId?.let {
                        CommandHistoryStore.appendStep(
                            context,
                            it,
                            "create_file(${cmd.title}: ${if (entry != null) "ok" else "failed"})",
                        )
                    }
                    if (entry != null) {
                        finishAndResumeListening("Created ${entry.name}. Anything else?", recordId)
                    } else {
                        finishAndResumeListening("Could not create ${cmd.title}.", recordId, CommandOutcomeStatus.FAILED)
                    }
                } else {
                    finishAndResumeListening("Created ${cmd.title}.", recordId)
                }
                null
            }

            is FastLocalCommand.SearchSfx -> {
                val ctx = context
                val ok = ctx != null && NexPilotFileWorkspace.openGoogleSfxSearch(ctx, cmd.query)
                recordId?.let { CommandHistoryStore.appendStep(context, it, "search_sfx(${cmd.query})") }
                val msg = if (ok) "Searching Google for ${cmd.query} sound effect." else "Unable to open browser search."
                finishAndResumeListening(msg, recordId, if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED)
                null
            }

            is FastLocalCommand.ImportLatestToEditor -> {
                recordId?.let { CommandHistoryStore.appendStep(context, it, "import_to_editor(${cmd.appLabel})") }
                val ctx = context
                if (ctx != null) {
                    val latest = NexPilotFileWorkspace.listRecentFiles(ctx, limit = 10).firstOrNull()
                    if (latest != null) {
                        val imported = NexPilotFileWorkspace.importFileIntoEditor(ctx, latest, cmd.packageName)
                        if (imported) {
                            finishAndResumeListening("Importing ${latest.name} into ${cmd.appLabel}.", recordId)
                        } else {
                            finishAndResumeListening("Could not share file to ${cmd.appLabel}.", recordId, CommandOutcomeStatus.FAILED)
                        }
                    } else {
                        finishAndResumeListening("No file found yet to import.", recordId, CommandOutcomeStatus.FAILED)
                    }
                } else {
                    finishAndResumeListening("Ready to import.", recordId)
                }
                null
            }

            is FastLocalCommand.CloseCurrentApp -> {
                var ok = false
                if (a11y != null) {
                    ok = if (cmd.swipeFromRecents) {
                        a11y.openRecents().also { if (it) delay(220L) } &&
                            a11y.performSwipe(cx, cy, cx, h * 0.12f, durationMs = 200L)
                    } else {
                        a11y.pressHome()
                    }
                }
                recordId?.let { CommandHistoryStore.appendStep(context, it, "close_current_app(${if (ok) "ok" else "failed"})") }
                if (ok) {
                    finishAndResumeListening(SpeechLanguageManager.closedApp(activeLang), recordId)
                } else {
                    finishAndResumeListening("Enable Accessibility Service to control apps.", recordId, CommandOutcomeStatus.FAILED)
                }
                null
            }

            is FastLocalCommand.CloseNamedApp -> {
                val ok = a11y?.pressHome() == true
                recordId?.let { CommandHistoryStore.appendStep(context, it, "close_app(${cmd.appLabel}: ${if (ok) "ok" else "failed"})") }
                val msg = if (ok) SpeechLanguageManager.closedApp(activeLang, cmd.appLabel) else "Enable Accessibility Service first."
                finishAndResumeListening(msg, recordId, if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED)
                null
            }

            FastLocalCommand.OpenGalleryPicker -> {
                val ok = context?.let { ctx ->
                    val pickerIntent = Intent(ctx, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(MainActivity.EXTRA_OPEN_PHOTO_PICKER, true)
                    }
                    runCatching { ctx.startActivity(pickerIntent); true }.getOrDefault(false)
                } ?: false
                recordId?.let { CommandHistoryStore.appendStep(context, it, "open_gallery_picker(${if (ok) "ok" else "failed"})") }
                finishAndResumeListening(
                    if (ok) "Opening gallery picker." else "Could not open gallery picker.",
                    recordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                )
                null
            }

            FastLocalCommand.GoHome -> {
                val ok = a11y?.pressHome() == true
                if (ok) {
                    screenContext.updateAfterAction(
                        currentPackage = a11y?.currentForegroundPackage(),
                        screenState = ScreenState.HOME,
                        lastCompletedAction = "home",
                        clearSearchQuery = true,
                        clearSelectedItem = true,
                        conversationLang = activeLang,
                    )
                }
                recordId?.let { CommandHistoryStore.appendStep(context, it, "home(${if (ok) "ok" else "failed"})") }
                finishAndResumeListening(
                    if (ok) SpeechLanguageManager.navHome(activeLang) else SpeechLanguageManager.accessibilityRequired(activeLang),
                    recordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId,
                    generation,
                )
                null
            }

            FastLocalCommand.GoBack -> {
                val ok = a11y?.pressBack() == true
                if (ok) {
                    screenContext.updateAfterAction(
                        currentPackage = a11y?.currentForegroundPackage(),
                        lastCompletedAction = "back",
                        clearSelectedItem = true,
                        conversationLang = activeLang,
                    )
                }
                recordId?.let { CommandHistoryStore.appendStep(context, it, "back(${if (ok) "ok" else "failed"})") }
                val msg = when {
                    a11y == null -> SpeechLanguageManager.accessibilityRequired(activeLang)
                    ok -> SpeechLanguageManager.navBack(activeLang)
                    else -> "Could not navigate back."
                }
                finishAndResumeListening(
                    msg,
                    recordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId,
                    generation,
                )
                null
            }

            FastLocalCommand.OpenRecents -> {
                val ok = a11y?.openRecents() == true
                if (ok) {
                    screenContext.updateAfterAction(
                        currentPackage = a11y?.currentForegroundPackage(),
                        screenState = ScreenState.OTHER,
                        lastCompletedAction = "recents",
                        clearSelectedItem = true,
                        conversationLang = activeLang,
                    )
                }
                recordId?.let { CommandHistoryStore.appendStep(context, it, "recents(${if (ok) "ok" else "failed"})") }
                finishAndResumeListening(
                    if (ok) SpeechLanguageManager.navRecents(activeLang) else SpeechLanguageManager.accessibilityRequired(activeLang),
                    recordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId,
                    generation,
                )
                null
            }

            is FastLocalCommand.PinchZoom -> {
                val ok = a11y?.performPinchZoom(cx, cy, cmd.zoomIn, commandId = commandId) == true
                val label = if (cmd.zoomIn) "zoom_in" else "zoom_out"
                recordId?.let { CommandHistoryStore.appendStep(context, it, "$label(${if (ok) "ok" else "failed"})") }
                val msg = when {
                    !ok -> "Gesture was cancelled."
                    cmd.zoomIn -> "Zoomed in."
                    else -> "Zoomed out."
                }
                finishAndResumeListening(msg, recordId, if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED, commandId, generation)
                null
            }

            is FastLocalCommand.DoubleTapCenter -> {
                val ok = a11y?.performDoubleTap(cx, cy, commandId = commandId) == true
                recordId?.let { CommandHistoryStore.appendStep(context, it, "double_tap(${if (ok) "ok" else "failed"})") }
                finishAndResumeListening(
                    if (ok) "Done. Anything else?" else "Gesture couldn't be completed.",
                    recordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId,
                    generation,
                )
                null
            }

            is FastLocalCommand.DragTrim -> {
                val timelineY = h * 0.78f
                val startX = if (cmd.dragRight) w * 0.36f else w * 0.64f
                val endX = if (cmd.dragRight) w * 0.68f else w * 0.32f
                val ok = a11y?.performDrag(startX, timelineY, endX, timelineY, commandId = commandId) == true
                val label = if (cmd.dragRight) "trim_right" else "trim_left"
                recordId?.let { CommandHistoryStore.appendStep(context, it, "$label(${if (ok) "ok" else "failed"})") }
                val msg = when {
                    !ok -> "Trim gesture couldn't run."
                    cmd.dragRight -> "Trimmed right."
                    else -> "Trimmed left."
                }
                finishAndResumeListening(msg, recordId, if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED, commandId, generation)
                null
            }

            is FastLocalCommand.SwipeDirection -> {
                val isVerticalScroll = cmd.direction == FastLocalCommand.SwipeDirection.Direction.UP ||
                    cmd.direction == FastLocalCommand.SwipeDirection.Direction.DOWN
                val label = when (cmd.direction) {
                    FastLocalCommand.SwipeDirection.Direction.UP -> if (cmd.isSmall) "scroll_down_small" else "scroll_down"
                    FastLocalCommand.SwipeDirection.Direction.DOWN -> if (cmd.isSmall) "scroll_up_small" else "scroll_up"
                    FastLocalCommand.SwipeDirection.Direction.LEFT -> "swipe_left"
                    FastLocalCommand.SwipeDirection.Direction.RIGHT -> "swipe_right"
                }
                val actionId = "$commandId:$label"
                if (!executionGuard.tryStartAction(
                        commandId = commandId,
                        actionId = actionId,
                        idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                        nonIdempotentKey = "gesture:$label",
                    )
                ) {
                    return null
                }

                runCatching {
                    Log.d("NexPilotExec", "action start cmd=$commandId action=$actionId small=${cmd.isSmall}")
                }
                executionGuard.recordState(
                    CommandExecutionRecord(
                        commandId = commandId,
                        recognitionSessionId = activeRecognitionSessionId,
                        actionId = actionId,
                        state = CommandExecutionState.EXECUTING,
                        stepIndex = 1,
                        actionStatus = ActionExecutionStatus.STARTED,
                    )
                )

                val down = cmd.direction == FastLocalCommand.SwipeDirection.Direction.UP
                val scrollResult = if (isVerticalScroll && a11y != null) {
                    _state.update { it.copy(commandState = CommandExecutionState.VERIFYING) }
                    a11y.executeBoundedScroll(
                        down = down,
                        isSmall = cmd.isSmall,
                        commandId = commandId,
                        actionId = actionId,
                    )
                } else {
                    null
                }

                val (dispatched, verifiedChange, actionStatus, msg) = when {
                    a11y == null -> Quad(
                        false,
                        false,
                        ActionExecutionStatus.FAILED,
                        SpeechLanguageManager.accessibilityRequired(activeLang),
                    )
                    isVerticalScroll && scrollResult != null -> when {
                        !scrollResult.dispatched -> Quad(
                            false,
                            false,
                            ActionExecutionStatus.FAILED,
                            "Could not perform gesture on this screen.",
                        )
                        scrollResult.screenChanged -> Quad(
                            true,
                            true,
                            ActionExecutionStatus.SUCCEEDED,
                            SpeechLanguageManager.scrolled(activeLang, down = down),
                        )
                        else -> Quad(
                            true,
                            false,
                            ActionExecutionStatus.UNKNOWN,
                            SpeechLanguageManager.scrollNoChange(activeLang, down = down),
                        )
                    }
                    else -> {
                        val isLeft = cmd.direction == FastLocalCommand.SwipeDirection.Direction.LEFT
                        val ok = if (isLeft) {
                            a11y.performSwipe(w * 0.80f, h * 0.50f, w * 0.20f, h * 0.50f, durationMs = 240L, commandId = commandId)
                        } else {
                            a11y.performSwipe(w * 0.20f, h * 0.50f, w * 0.80f, h * 0.50f, durationMs = 240L, commandId = commandId)
                        }
                        Quad(
                            ok,
                            ok,
                            if (ok) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.FAILED,
                            if (ok) SpeechLanguageManager.swiped(activeLang, left = isLeft) else "Could not perform gesture on this screen.",
                        )
                    }
                }

                executionGuard.markActionStatus(commandId, actionId, actionStatus)
                runCatching {
                    Log.d("NexPilotExec", "action end cmd=$commandId action=$actionId status=$actionStatus dispatched=$dispatched changed=$verifiedChange")
                }
                if (dispatched) {
                    val livePkg = a11y?.currentForegroundPackage()
                    screenContext.updateAfterAction(
                        currentPackage = livePkg,
                        lastCompletedAction = label,
                        conversationLang = activeLang,
                    )
                }
                recordId?.let {
                    val outcomeTag = when (actionStatus) {
                        ActionExecutionStatus.SUCCEEDED -> "ok"
                        ActionExecutionStatus.UNKNOWN -> "no_change"
                        else -> "failed"
                    }
                    CommandHistoryStore.appendStep(context, it, "$label($outcomeTag)")
                }
                finishAndResumeListening(
                    msg,
                    recordId,
                    if (actionStatus == ActionExecutionStatus.SUCCEEDED) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId,
                    generation,
                )
                null
            }
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private suspend fun executeSmartScreenCommand(
        cmd: SmartScreenCommand,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        val a11y = NexPilotAccessibilityService.instance
        if (a11y == null) {
            finishAndResumeListening(
                message = SpeechLanguageManager.accessibilityRequired(activeLang),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }
        when (cmd) {
            is SmartScreenCommand.SearchMedia -> executeMediaSearchWorkflow(a11y, cmd, recordId, commandId, generation)
            is SmartScreenCommand.SelectScreenItem -> executeSelectScreenItemWorkflow(a11y, cmd, recordId, commandId, generation)
            SmartScreenCommand.PlaySelectedMedia -> executePlaySelectedWorkflow(a11y, recordId, commandId, generation)
        }
    }

    private suspend fun executeMediaSearchWorkflow(
        a11y: NexPilotAccessibilityService,
        cmd: SmartScreenCommand.SearchMedia,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        // 1. Launch app ONCE only if not already foreground (using strict install-status resolver)
        val initialPkg = a11y.currentForegroundPackage()
        if (initialPkg != cmd.appPackage) {
            val outcome = launchAppOutcome(cmd.appPackage, cmd.appLabel)
            val launched = outcome is AppLaunchOutcome.Launched
            recordId?.let {
                CommandHistoryStore.appendStep(context, it, "open_app(${cmd.appLabel}: ${outcome::class.simpleName})")
            }
            if (!launched) {
                val failMsg = when (outcome) {
                    is AppLaunchOutcome.InstalledButNotLaunchable ->
                        SpeechLanguageManager.appInstalledCannotLaunch(activeLang, cmd.appLabel)
                    is AppLaunchOutcome.UnknownOrUnverified ->
                        SpeechLanguageManager.appStatusUnknown(activeLang, cmd.appLabel)
                    else -> SpeechLanguageManager.searchFailed(activeLang, cmd.query)
                }
                finishAndResumeListening(
                    message = failMsg,
                    recordId = recordId,
                    status = CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }
            var ready = false
            for (attempt in 1..10) {
                if (!isActiveCommand(commandId, generation)) return
                delay(320L)
                if (a11y.currentForegroundPackage() == cmd.appPackage) {
                    ready = true
                    break
                }
            }
            if (!ready && !isActiveCommand(commandId, generation)) return
        }

        // Single calm progress announcement (never repeated in a loop)
        val searchingMsg = SpeechLanguageManager.searchingFor(activeLang, cmd.query)
        ControlStateHolder.updateLastAction(searchingMsg)
        voiceManager?.speak(searchingMsg)

        // 2. Locate editable search field or tap the search icon ONCE
        var (_, dims, nodes) = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson())
        var inputNode = ScreenElementAnalyzer.findSearchInputNode(nodes)
        if (inputNode == null) {
            val trigger = ScreenElementAnalyzer.findSearchTriggerNode(nodes, dims.second)
            if (trigger == null) {
                finishAndResumeListening(
                    message = SpeechLanguageManager.searchInputNotFound(activeLang),
                    recordId = recordId,
                    status = CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }
            val tappedTrigger = a11y.clickNodePreferAccessibility(
                nodeId = trigger.clickTargetNodeId,
                fallbackX = trigger.bounds.centerX.toFloat(),
                fallbackY = trigger.bounds.centerY.toFloat(),
                commandId = commandId,
            )
            recordId?.let {
                CommandHistoryStore.appendStep(context, it, "tap_search_icon(${if (tappedTrigger) "ok" else "failed"})")
            }
            if (!tappedTrigger || !isActiveCommand(commandId, generation)) {
                finishAndResumeListening(
                    message = SpeechLanguageManager.searchInputNotFound(activeLang),
                    recordId = recordId,
                    status = CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }
            for (attempt in 1..7) {
                if (!isActiveCommand(commandId, generation)) return
                delay(300L)
                val refreshed = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson())
                dims = refreshed.second
                nodes = refreshed.third
                inputNode = ScreenElementAnalyzer.findSearchInputNode(nodes)
                if (inputNode != null) break
            }
        }

        if (inputNode == null || !isActiveCommand(commandId, generation)) {
            finishAndResumeListening(
                message = SpeechLanguageManager.searchInputNotFound(activeLang),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        // 3. Type preserved query ONCE and submit ONCE (non-idempotent per commandId)
        val searchActionId = "$commandId:youtube_search"
        if (!executionGuard.tryStartAction(
                commandId = commandId,
                actionId = searchActionId,
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "youtube:search",
            )
        ) {
            return
        }
        val typedAndSubmitted = a11y.typeAndSearch(
            nodeId = inputNode.nodeId,
            x = inputNode.bounds.centerX.toFloat(),
            y = inputNode.bounds.centerY.toFloat(),
            text = cmd.query,
            submit = true,
            commandId = commandId,
        )
        executionGuard.markActionStatus(
            commandId,
            searchActionId,
            if (typedAndSubmitted) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.FAILED,
        )
        recordId?.let {
            CommandHistoryStore.appendStep(context, it, "search_once(${cmd.query}: ${if (typedAndSubmitted) "ok" else "failed"})")
        }
        if (!typedAndSubmitted) {
            finishAndResumeListening(
                message = SpeechLanguageManager.searchFailed(activeLang, cmd.query),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        // 4. Wait for search results to appear (do NOT repeat search, do NOT scroll automatically)
        var resultsVisible = false
        var latestPkg = cmd.appPackage
        var latestDims = dims
        var latestNodes = nodes
        for (attempt in 1..10) {
            if (!isActiveCommand(commandId, generation)) return
            delay(400L)
            val parsed = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson())
            latestPkg = parsed.first.ifBlank { cmd.appPackage }
            latestDims = parsed.second
            latestNodes = parsed.third
            if (ScreenElementAnalyzer.hasSearchResults(latestNodes, latestDims.first, latestDims.second, cmd.query)) {
                resultsVisible = true
                break
            }
        }

        val visibleItems = ScreenElementAnalyzer.extractResultItems(
            nodes = latestNodes,
            screenWidth = latestDims.first,
            screenHeight = latestDims.second,
            kind = ScreenItemKind.SONG_VIDEO,
        )
        screenContext.updateAfterAction(
            currentPackage = latestPkg,
            screenState = if (resultsVisible) ScreenState.SEARCH_RESULTS else ScreenState.OTHER,
            lastCompletedAction = "search(${cmd.query})",
            lastSearchQuery = cmd.query,
            visibleItems = visibleItems,
            clearSelectedItem = true,
            conversationLang = activeLang,
        )

        // 5. Search-only requests STOP immediately once results are visible!
        if (!cmd.autoPlay) {
            val doneMsg = if (resultsVisible) {
                SpeechLanguageManager.searchResultsReady(activeLang, cmd.query)
            } else {
                SpeechLanguageManager.searchFailed(activeLang, cmd.query)
            }
            finishAndResumeListening(
                message = doneMsg,
                recordId = recordId,
                status = if (resultsVisible) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        // 6. Auto-play song request: pick exact/closest title match, ask if ambiguous, verify playback honestly
        when (val match = ScreenElementAnalyzer.evaluateSongMatch(visibleItems, cmd.query)) {
            SongMatchEvaluation.NoMatch -> {
                finishAndResumeListening(
                    message = if (visibleItems.isEmpty()) {
                        SpeechLanguageManager.resultNotFound(activeLang, null, false)
                    } else {
                        SpeechLanguageManager.searchResultsReady(activeLang, cmd.query)
                    },
                    recordId = recordId,
                    status = CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = generation,
                )
            }

            is SongMatchEvaluation.Ambiguous -> {
                finishAndResumeListening(
                    message = SpeechLanguageManager.multipleSongsFound(activeLang, match.candidates.map { it.title }),
                    recordId = recordId,
                    status = CommandOutcomeStatus.COMPLETED,
                    commandId = commandId,
                    generation = generation,
                )
            }

            is SongMatchEvaluation.BestMatch -> {
                val item = match.item
                val openActionId = "$commandId:youtube_open_song"
                if (!executionGuard.tryStartAction(
                        commandId = commandId,
                        actionId = openActionId,
                        idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                        nonIdempotentKey = "youtube:open_song",
                    )
                ) {
                    return
                }
                val clicked = a11y.clickNodePreferAccessibility(
                    nodeId = item.clickTargetNodeId,
                    fallbackX = item.bounds.centerX.toFloat(),
                    fallbackY = item.bounds.centerY.toFloat(),
                    commandId = commandId,
                )
                executionGuard.markActionStatus(
                    commandId,
                    openActionId,
                    if (clicked) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.FAILED,
                )
                recordId?.let {
                    CommandHistoryStore.appendStep(context, it, "open_song(${item.title.take(40)}: ${if (clicked) "ok" else "failed"})")
                }
                if (!clicked) {
                    finishAndResumeListening(
                        message = SpeechLanguageManager.resultNotFound(activeLang, item.position, false),
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                        commandId = commandId,
                        generation = generation,
                    )
                    return
                }
                screenContext.updateAfterAction(
                    currentPackage = latestPkg,
                    screenState = ScreenState.MEDIA_PLAYER,
                    lastCompletedAction = "open_song(${item.title})",
                    selectedItem = item,
                    conversationLang = activeLang,
                )
                verifyOrTriggerPlayback(a11y, item.title, recordId, commandId, generation)
            }
        }
    }

    private suspend fun executeSelectScreenItemWorkflow(
        a11y: NexPilotAccessibilityService,
        cmd: SmartScreenCommand.SelectScreenItem,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        var latestPkg = a11y.currentForegroundPackage()
        var items = emptyList<VisibleResultItem>()
        var lastTreeHash = 0

        // Never auto-scroll when the command forbids scrolling (e.g. first/visible song) or when
        // YouTube exposes zero reliable items. At most 1 bounded scroll when explicitly looking
        // for a higher ordinal position on a readable list.
        val maxScrollAttempts = if (cmd.allowScroll && !cmd.isLast && cmd.position != null && cmd.kind != ScreenItemKind.BUTTON) 1 else 0
        for (attempt in 0..maxScrollAttempts) {
            if (!isActiveCommand(commandId, generation)) return
            val tree = a11y.dumpUiHierarchyJson()
            val treeHash = tree.toString().hashCode()
            val (pkg, dims, nodes) = ScreenElementAnalyzer.parseHierarchy(tree)
            latestPkg = pkg.ifBlank { latestPkg }
            items = ScreenElementAnalyzer.extractResultItems(
                nodes = nodes,
                screenWidth = dims.first,
                screenHeight = dims.second,
                kind = cmd.kind,
                side = cmd.side,
            )
            // Stop safely if no reliable results are exposed — never scroll or guess blindly.
            if (items.isEmpty()) break
            val neededIndex = if (cmd.isLast) items.lastIndex else (cmd.position ?: 1) - 1
            if (neededIndex in items.indices) break
            if (attempt >= maxScrollAttempts || (attempt > 0 && treeHash == lastTreeHash)) break
            lastTreeHash = treeHash
            val scrollRes = a11y.executeBoundedScroll(
                down = true,
                isSmall = false,
                commandId = commandId,
                actionId = "$commandId:select_scroll_${attempt + 1}",
            )
            if (!scrollRes.dispatched || !scrollRes.screenChanged) break
        }

        val targetItem = if (cmd.isLast) {
            items.lastOrNull()
        } else {
            val pos = cmd.position ?: 1
            items.firstOrNull { it.position == pos }
        }

        if (targetItem == null) {
            val msg = if (items.isEmpty() && latestPkg == SmartCommandParser.YOUTUBE_PACKAGE && cmd.kind == ScreenItemKind.SONG_VIDEO) {
                SpeechLanguageManager.youtubeResultsUnreadable(activeLang)
            } else {
                SpeechLanguageManager.resultNotFound(activeLang, cmd.position, cmd.isLast)
            }
            finishAndResumeListening(
                message = msg,
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        if (!isActiveCommand(commandId, generation)) return
        val selectActionId = "$commandId:select_item_${targetItem.position}"
        if (!executionGuard.tryStartAction(
                commandId = commandId,
                actionId = selectActionId,
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "youtube:select_result",
            )
        ) {
            return
        }
        val clicked = a11y.clickNodePreferAccessibility(
            nodeId = targetItem.clickTargetNodeId,
            fallbackX = targetItem.bounds.centerX.toFloat(),
            fallbackY = targetItem.bounds.centerY.toFloat(),
            commandId = commandId,
        )
        executionGuard.markActionStatus(
            commandId,
            selectActionId,
            if (clicked) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.FAILED,
        )
        recordId?.let {
            CommandHistoryStore.appendStep(
                context,
                it,
                "select_item(pos=${targetItem.position}, ${targetItem.title.take(36)}: ${if (clicked) "ok" else "failed"})",
            )
        }
        if (!clicked) {
            finishAndResumeListening(
                message = SpeechLanguageManager.resultNotFound(activeLang, cmd.position, cmd.isLast),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        screenContext.updateAfterAction(
            currentPackage = latestPkg,
            screenState = if (cmd.autoPlay) ScreenState.MEDIA_PLAYER else ScreenState.OTHER,
            lastCompletedAction = "select_item(${targetItem.position})",
            visibleItems = items,
            selectedItem = targetItem,
            conversationLang = activeLang,
        )

        if (cmd.autoPlay) {
            verifyOrTriggerPlayback(a11y, targetItem.title, recordId, commandId, generation)
        } else {
            finishAndResumeListening(
                message = SpeechLanguageManager.openingResult(activeLang, targetItem.position, cmd.isLast, targetItem.title),
                recordId = recordId,
                status = CommandOutcomeStatus.COMPLETED,
                commandId = commandId,
                generation = generation,
            )
        }
    }

    private suspend fun executePlaySelectedWorkflow(
        a11y: NexPilotAccessibilityService,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        val selectedTitle = screenContext.getSnapshot().selectedItem?.title
        verifyOrTriggerPlayback(
            a11y = a11y,
            title = selectedTitle,
            recordId = recordId,
            commandId = commandId,
            generation = generation,
            requireExplicitPlayControlIfMissing = true,
        )
    }

    private suspend fun verifyOrTriggerPlayback(
        a11y: NexPilotAccessibilityService,
        title: String?,
        recordId: String?,
        commandId: String,
        generation: Long,
        requireExplicitPlayControlIfMissing: Boolean = false,
    ) {
        val label = title?.takeIf { it.isNotBlank() } ?: "song"
        _state.update { it.copy(commandState = CommandExecutionState.VERIFYING) }

        // Read-only polling window so YouTube has time to load/buffer the watch page.
        var nodes: List<ScreenNode> = emptyList()
        var initialPlaybackSec: Int? = null
        var started = false
        for (attempt in 1..6) {
            if (!isActiveCommand(commandId, generation)) return
            delay(500L)
            nodes = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson()).third
            val currentSec = ScreenElementAnalyzer.extractPlaybackTimeSeconds(nodes)
            if (initialPlaybackSec == null && currentSec != null) {
                initialPlaybackSec = currentSec
            }
            val timeAdvanced = initialPlaybackSec != null && currentSec != null && currentSec > initialPlaybackSec
            val pauseVisible = ScreenElementAnalyzer.findPauseButton(nodes) != null
            val audioActive = a11y.isMediaAudioActive()
            if (pauseVisible || audioActive || timeAdvanced) {
                started = true
                break
            }
            // If an explicit Play button is already visible after the first second, proceed to tap once.
            if (attempt >= 2 && ScreenElementAnalyzer.findPlayButton(nodes) != null) {
                break
            }
        }

        if (started) {
            finishAndResumeListening(
                message = SpeechLanguageManager.playingSong(activeLang, label),
                recordId = recordId,
                status = CommandOutcomeStatus.COMPLETED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        val playBtn = ScreenElementAnalyzer.findPlayButton(nodes)
        if (playBtn == null) {
            val msg = if (requireExplicitPlayControlIfMissing) {
                SpeechLanguageManager.noPlayControlFound(activeLang)
            } else {
                SpeechLanguageManager.playbackNotVerified(activeLang, title)
            }
            finishAndResumeListening(
                message = msg,
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        val playActionId = "$commandId:youtube_tap_play"
        if (!executionGuard.tryStartAction(
                commandId = commandId,
                actionId = playActionId,
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "youtube:tap_play",
            )
        ) {
            return
        }

        val tappedPlay = a11y.clickNodePreferAccessibility(
            nodeId = playBtn.clickTargetNodeId,
            fallbackX = playBtn.bounds.centerX.toFloat(),
            fallbackY = playBtn.bounds.centerY.toFloat(),
            commandId = commandId,
        )
        executionGuard.markActionStatus(
            commandId,
            playActionId,
            if (tappedPlay) ActionExecutionStatus.STARTED else ActionExecutionStatus.FAILED,
        )
        recordId?.let {
            CommandHistoryStore.appendStep(context, it, "tap_play(${if (tappedPlay) "ok" else "failed"})")
        }

        var startedNow = false
        var postInitialSec: Int? = initialPlaybackSec
        for (attempt in 1..4) {
            if (!isActiveCommand(commandId, generation)) return
            delay(450L)
            val postNodes = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson()).third
            val currentSec = ScreenElementAnalyzer.extractPlaybackTimeSeconds(postNodes)
            if (postInitialSec == null && currentSec != null) {
                postInitialSec = currentSec
            }
            val timeAdvanced = postInitialSec != null && currentSec != null && currentSec > postInitialSec
            if (ScreenElementAnalyzer.findPauseButton(postNodes) != null || a11y.isMediaAudioActive() || timeAdvanced) {
                startedNow = true
                break
            }
        }
        executionGuard.markActionStatus(
            commandId,
            playActionId,
            if (startedNow) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.UNKNOWN,
        )
        finishAndResumeListening(
            message = if (startedNow) {
                SpeechLanguageManager.playingSong(activeLang, label)
            } else {
                SpeechLanguageManager.playbackNotVerified(activeLang, title)
            },
            recordId = recordId,
            status = if (startedNow) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
            commandId = commandId,
            generation = generation,
        )
    }

    private suspend fun handlePhotoEditAction(options: PhotoEditOptions, recordId: String?): Boolean {
        val ctx = context
        val sourceUri = NexPilotFileWorkspace.lastPickedMediaUris.firstOrNull { uri ->
            val mime = ctx?.contentResolver?.getType(uri).orEmpty()
            mime.startsWith("image/") || (!mime.startsWith("video/") && uri.toString().lowercase().let {
                it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") || it.endsWith(".webp") || !it.contains("video")
            })
        }
        if (ctx == null || sourceUri == null) {
            finishAndResumeListening(
                message = SpeechLanguageManager.pickMediaFirst(activeLang, isVideo = false),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
            )
            return false
        }
        val saved = PhotoEditingEngine.editAndSave(ctx, sourceUri, options).getOrNull()
        recordId?.let {
            CommandHistoryStore.appendStep(context, it, "photo_edit(${if (saved != null) "saved:${saved.name}" else "failed"})")
        }
        return if (saved != null) {
            finishAndResumeListening(SpeechLanguageManager.photoSaved(activeLang), recordId)
            true
        } else {
            finishAndResumeListening("Could not save the edited photo.", recordId, CommandOutcomeStatus.FAILED)
            false
        }
    }

    private suspend fun handleLoginAssistAction(
        cmd: FastLocalCommand.LoginAssist,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        val targetLabel = cmd.appLabel
        if (!cmd.packageName.isNullOrBlank()) {
            val launched = openAppFast(cmd.packageName, cmd.appLabel)
            recordId?.let {
                CommandHistoryStore.appendStep(context, it, "login_open_app(${cmd.packageName}: ${if (launched) "ok" else "failed"})")
            }
            if (launched) delay(900L)
        }
        if (!isActiveCommand(commandId, generation)) return

        val a11y = NexPilotAccessibilityService.instance
        if (a11y != null) {
            // Inspect live UI purely locally to check login/security state — NEVER log or send credentials.
            val uiTree = a11y.dumpUiHierarchyJson()
            val isLogin = SensitiveActionGuard.isLoginScreen(uiTree)
            val isSecurityChallenge = SensitiveActionGuard.hasPasswordOrOtpScreen(uiTree)
            recordId?.let {
                CommandHistoryStore.appendStep(context, it, "login_screen_check(login=$isLogin, security=$isSecurityChallenge)")
            }
            val msg = if (isLogin || isSecurityChallenge) {
                SpeechLanguageManager.loginSecureHandoff(activeLang, targetLabel)
            } else if (!cmd.packageName.isNullOrBlank()) {
                SpeechLanguageManager.loginAlreadySignedIn(activeLang, targetLabel)
            } else {
                SpeechLanguageManager.loginSecureHandoff(activeLang, targetLabel)
            }
            finishAndResumeListening(
                message = msg,
                recordId = recordId,
                status = CommandOutcomeStatus.COMPLETED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        finishAndResumeListening(
            message = SpeechLanguageManager.loginSecureHandoff(activeLang, targetLabel),
            recordId = recordId,
            status = CommandOutcomeStatus.COMPLETED,
            commandId = commandId,
            generation = generation,
        )
    }

    private suspend fun handleVnEditWorkflowAction(
        cmd: FastLocalCommand.VnEditWorkflow,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        val ctx = context
        val plan = cmd.plan
        var srtEntry: WorkspaceFileEntry? = null
        if (ctx != null && plan.addTeluguCaptions) {
            val captionLines = VnEditPlanner.buildCaptionLinesForStyle(plan, activeLang)
            srtEntry = NexPilotFileWorkspace.createSrtSubtitleFile(
                ctx,
                "nexpilot_${plan.style.name.lowercase()}_captions",
                captionLines,
            ).getOrNull()
            srtEntry?.let { entry ->
                recordId?.let { CommandHistoryStore.appendStep(ctx, it, "captions_srt_created(${entry.name})") }
            }
        }

        if (ctx == null) {
            finishAndResumeListening(
                message = SpeechLanguageManager.vnPlanReady(activeLang, plan.style.label, openedVn = false),
                recordId = recordId,
                status = CommandOutcomeStatus.COMPLETED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        var vnApp = InstalledAppsHelper.resolveApp(ctx, "vn")
        if (vnApp == null && cmd.checkInstallFirst) {
            val storeOpened = PlayStoreInstaller.openListingOrSearch(ctx, "vn video editor")
            recordId?.let { CommandHistoryStore.appendStep(ctx, it, "vn_play_store(${if (storeOpened) "ok" else "failed"})") }
            if (storeOpened) {
                val pendingMsg = SpeechLanguageManager.installPendingStore(activeLang, "VN Video Editor")
                ControlStateHolder.updateLastAction(pendingMsg)
                voiceManager?.speak(pendingMsg)
                vnApp = PlayStoreInstaller.awaitInstalledPackage(
                    context = ctx,
                    appQuery = "vn video editor",
                    targetPackage = VnEditPlanner.VN_FALLBACK_PACKAGE,
                    timeoutMs = 75_000L,
                    pollIntervalMs = 2_500L,
                    isStillActive = { isActiveCommand(commandId, generation) },
                )
            }
        }
        if (!isActiveCommand(commandId, generation)) return

        val pickedMedia = NexPilotFileWorkspace.lastPickedMediaUris.firstOrNull()
        val pickedEntry = pickedMedia?.let { uri ->
            val mime = ctx.contentResolver.getType(uri) ?: "video/mp4"
            WorkspaceFileEntry(
                name = uri.lastPathSegment ?: "selected_media",
                uri = uri,
                mimeType = mime,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis(),
            )
        }

        val openedVn = if (vnApp != null) {
            val imported = when {
                pickedEntry != null -> NexPilotFileWorkspace.importFileIntoEditor(ctx, pickedEntry, vnApp.packageName)
                srtEntry != null -> NexPilotFileWorkspace.importFileIntoEditor(ctx, srtEntry, vnApp.packageName)
                else -> false
            }
            imported || openAppFast(vnApp.packageName, vnApp.displayName)
        } else {
            false
        }

        recordId?.let {
            CommandHistoryStore.appendStep(
                ctx,
                it,
                "vn_edit_plan(style=${plan.style.name}, ratio=${plan.aspectRatio}, opened=$openedVn, hasMedia=${pickedMedia != null})",
            )
        }

        val msg = when {
            pickedMedia == null && !openedVn -> SpeechLanguageManager.pickMediaFirst(activeLang, isVideo = true)
            else -> SpeechLanguageManager.vnPlanReady(activeLang, plan.style.label, openedVn = openedVn)
        }
        finishAndResumeListening(
            message = msg,
            recordId = recordId,
            status = if (openedVn || srtEntry != null) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
            commandId = commandId,
            generation = generation,
        )
    }

    /**
     * Executes Chrome New Tab exactly once per commandId with strict non-idempotent protection
     * and read-only post-click verification (NEVER blindly retries creating a tab).
     */
    private suspend fun handleChromeNewTabAction(
        cmd: FastLocalCommand.ChromeNewTab,
        recordId: String?,
        commandId: String,
        generation: Long,
    ) {
        val actionId = "$commandId:chrome_new_tab"
        if (!executionGuard.tryStartAction(
                commandId = commandId,
                actionId = actionId,
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "chrome:create_new_tab",
            )
        ) {
            return
        }

        val a11y = NexPilotAccessibilityService.instance
        if (a11y == null) {
            executionGuard.markActionStatus(commandId, actionId, ActionExecutionStatus.FAILED)
            finishAndResumeListening(
                message = SpeechLanguageManager.accessibilityRequired(activeLang),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        // 1. Ensure Chrome is in the foreground (without claiming missing if unlaunchable/unverified)
        if (cmd.openChromeFirst || a11y.currentForegroundPackage() != InstalledAppsHelper.CHROME_PACKAGE) {
            val launchOutcome = launchAppOutcome(InstalledAppsHelper.CHROME_PACKAGE, "Chrome")
            when (launchOutcome) {
                is AppLaunchOutcome.Launched -> {
                    var chromeReady = false
                    for (attempt in 1..10) {
                        if (!isActiveCommand(commandId, generation)) return
                        delay(300L)
                        if (a11y.currentForegroundPackage() == InstalledAppsHelper.CHROME_PACKAGE) {
                            chromeReady = true
                            break
                        }
                    }
                    if (!chromeReady && !isActiveCommand(commandId, generation)) return
                }

                is AppLaunchOutcome.InstalledButNotLaunchable -> {
                    executionGuard.markActionStatus(commandId, actionId, ActionExecutionStatus.FAILED)
                    finishAndResumeListening(
                        message = SpeechLanguageManager.appInstalledCannotLaunch(activeLang, "Chrome"),
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                        commandId = commandId,
                        generation = generation,
                    )
                    return
                }

                is AppLaunchOutcome.UnknownOrUnverified -> {
                    executionGuard.markActionStatus(commandId, actionId, ActionExecutionStatus.UNKNOWN)
                    finishAndResumeListening(
                        message = SpeechLanguageManager.appStatusUnknown(activeLang, "Chrome"),
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                        commandId = commandId,
                        generation = generation,
                    )
                    return
                }

                is AppLaunchOutcome.NotInstalled -> {
                    executionGuard.markActionStatus(commandId, actionId, ActionExecutionStatus.FAILED)
                    val ctx = context
                    val openedStore = ctx != null &&
                        PlayStoreInstaller.checkInstallStatus(ctx, InstalledAppsHelper.CHROME_PACKAGE) == AppInstallStatus.NOT_INSTALLED &&
                        PlayStoreInstaller.openListingOrSearch(ctx, "chrome")
                    finishAndResumeListening(
                        message = if (openedStore) {
                            SpeechLanguageManager.notInstalledOpeningStore(activeLang, "Chrome")
                        } else {
                            "Chrome isn't installed."
                        },
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                        commandId = commandId,
                        generation = generation,
                    )
                    return
                }
            }
        }

        if (!isActiveCommand(commandId, generation)) return
        val (_, _, beforeNodes) = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson())
        val beforeCount = ScreenElementAnalyzer.extractChromeTabCount(beforeNodes)
        val beforeHasNtp = ScreenElementAnalyzer.isChromeNewTabPage(beforeNodes)

        // 2. Single progress announcement (NEVER repeated)
        if (executionGuard.tryMarkProgressSpoken(commandId, "progress:new_tab")) {
            val progressMsg = SpeechLanguageManager.creatingNewTab(activeLang)
            ControlStateHolder.updateLastAction(progressMsg)
            voiceManager?.speak(progressMsg)
        }

        // 3. Click Chrome's New Tab button AT MOST ONCE (or open switcher once only to expose + button)
        var newTabBtn = ScreenElementAnalyzer.findChromeNewTabButton(beforeNodes)
        if (newTabBtn == null) {
            val switcher = ScreenElementAnalyzer.findChromeTabSwitcherButton(beforeNodes)
            if (switcher != null) {
                a11y.clickNodePreferAccessibility(
                    nodeId = switcher.clickTargetNodeId,
                    fallbackX = switcher.bounds.centerX.toFloat(),
                    fallbackY = switcher.bounds.centerY.toFloat(),
                    commandId = commandId,
                )
                delay(420L)
                if (!isActiveCommand(commandId, generation)) return
                val (_, _, switcherNodes) = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson())
                newTabBtn = ScreenElementAnalyzer.findChromeNewTabButton(switcherNodes)
            }
        }

        if (newTabBtn == null) {
            executionGuard.markActionStatus(commandId, actionId, ActionExecutionStatus.FAILED)
            recordId?.let { CommandHistoryStore.appendStep(context, it, "chrome_new_tab(button_not_found)") }
            finishAndResumeListening(
                message = SpeechLanguageManager.newTabNotVerified(activeLang),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        val tapped = a11y.clickNodePreferAccessibility(
            nodeId = newTabBtn.clickTargetNodeId,
            fallbackX = newTabBtn.bounds.centerX.toFloat(),
            fallbackY = newTabBtn.bounds.centerY.toFloat(),
            commandId = commandId,
        )
        if (!tapped) {
            executionGuard.markActionStatus(commandId, actionId, ActionExecutionStatus.UNKNOWN)
            recordId?.let { CommandHistoryStore.appendStep(context, it, "chrome_new_tab(tap_uncertain)") }
            finishAndResumeListening(
                message = SpeechLanguageManager.newTabNotVerified(activeLang),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
                commandId = commandId,
                generation = generation,
            )
            return
        }

        // 4. VERIFYING state — read-only checks only; NEVER click New Tab a second time!
        _state.update { it.copy(commandState = CommandExecutionState.VERIFYING) }
        executionGuard.recordState(
            CommandExecutionRecord(
                commandId = commandId,
                recognitionSessionId = activeRecognitionSessionId,
                actionId = actionId,
                state = CommandExecutionState.VERIFYING,
                stepIndex = 1,
                actionStatus = ActionExecutionStatus.STARTED,
            )
        )

        var verified = false
        for (attempt in 1..6) {
            if (!isActiveCommand(commandId, generation)) return
            delay(320L)
            val (afterPkg, _, afterNodes) = ScreenElementAnalyzer.parseHierarchy(a11y.dumpUiHierarchyJson())
            val afterCount = ScreenElementAnalyzer.extractChromeTabCount(afterNodes)
            if (ScreenElementAnalyzer.verifyNewTabCreated(
                    beforeCount = beforeCount,
                    afterCount = afterCount,
                    beforeHasNewTabPage = beforeHasNtp,
                    afterNodes = afterNodes,
                    afterPkg = afterPkg,
                )
            ) {
                verified = true
                break
            }
        }

        executionGuard.markActionStatus(
            commandId = commandId,
            actionId = actionId,
            status = if (verified) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.UNKNOWN,
        )
        recordId?.let {
            CommandHistoryStore.appendStep(
                context,
                it,
                "chrome_new_tab(${if (verified) "verified" else "unverified"})",
            )
        }
        screenContext.updateAfterAction(
            currentPackage = InstalledAppsHelper.CHROME_PACKAGE,
            screenState = ScreenState.OTHER,
            lastCompletedAction = "chrome_new_tab",
            conversationLang = activeLang,
        )
        finishAndResumeListening(
            message = if (verified) {
                SpeechLanguageManager.newTabCreated(activeLang)
            } else {
                SpeechLanguageManager.newTabNotVerified(activeLang)
            },
            recordId = recordId,
            status = if (verified) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
            commandId = commandId,
            generation = generation,
        )
    }

    private suspend fun handleVideoEditAction(
        trimStartMs: Long,
        trimEndMs: Long?,
        removeAudio: Boolean,
        rotationDegrees: Float,
        targetHeightPx: Int?,
        recordId: String?,
    ): Boolean {
        val ctx = context
        val sourceUri = NexPilotFileWorkspace.lastPickedMediaUris.firstOrNull { uri ->
            val mime = ctx?.contentResolver?.getType(uri).orEmpty()
            mime.startsWith("video/") || uri.toString().lowercase().contains("video")
        }
        if (ctx == null || sourceUri == null) {
            finishAndResumeListening(
                message = SpeechLanguageManager.pickMediaFirst(activeLang, isVideo = true),
                recordId = recordId,
                status = CommandOutcomeStatus.FAILED,
            )
            return false
        }
        ControlStateHolder.updateLastAction("Exporting video...")
        val output = VideoEditingEngine.exportVideo(
            context = ctx,
            plan = VideoEditPlan(
                sourceUri = sourceUri,
                trimStartMs = trimStartMs,
                trimEndMs = trimEndMs,
                removeAudio = removeAudio,
                rotationDegrees = rotationDegrees,
                targetHeightPx = targetHeightPx,
            ),
            onProgress = { pct ->
                ControlStateHolder.updateLastAction("Exporting video $pct%...")
            },
        ).getOrNull()
        recordId?.let {
            CommandHistoryStore.appendStep(
                context,
                it,
                "video_edit(${if (output != null) "saved:${output.fileEntry.name}" else "failed"})",
            )
        }
        return if (output != null) {
            finishAndResumeListening(SpeechLanguageManager.videoSaved(activeLang), recordId)
            true
        } else {
            finishAndResumeListening("Could not export edited video.", recordId, CommandOutcomeStatus.FAILED)
            false
        }
    }

    private suspend fun handleCallContactAction(recipient: String, recordId: String?): Boolean {
        val ctx = context ?: return false
        val phone = when (val res = ContactResolver.findContact(ctx, recipient)) {
            is ContactLookupResult.Found -> res.contact.phoneNumber
            is ContactLookupResult.MultipleMatches -> {
                finishAndResumeListening(
                    SpeechLanguageManager.multipleContacts(activeLang, res.matches.map { it.displayName }),
                    recordId,
                    CommandOutcomeStatus.CANCELLED,
                )
                return false
            }
            ContactLookupResult.NotFound, ContactLookupResult.PermissionRequired -> {
                recipient.takeIf { it.any(Char::isDigit) }
            }
        }
        val opened = PhoneActionManager.openDialer(ctx, phone)
        recordId?.let { CommandHistoryStore.appendStep(context, it, "open_dialer($recipient: ${if (opened) "ok" else "failed"})") }
        finishAndResumeListening(
            if (opened) SpeechLanguageManager.confirmCall(activeLang, recipient) else "Could not open phone dialer.",
            recordId,
            if (opened) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
        )
        return opened
    }

    private suspend fun handleSmsComposeAction(recipient: String, message: String, recordId: String?): Boolean {
        val ctx = context ?: return false
        val phone = when (val res = ContactResolver.findContact(ctx, recipient)) {
            is ContactLookupResult.Found -> res.contact.phoneNumber
            is ContactLookupResult.MultipleMatches -> {
                finishAndResumeListening(
                    SpeechLanguageManager.multipleContacts(activeLang, res.matches.map { it.displayName }),
                    recordId,
                    CommandOutcomeStatus.CANCELLED,
                )
                return false
            }
            ContactLookupResult.NotFound, ContactLookupResult.PermissionRequired -> {
                recipient.takeIf { it.any(Char::isDigit) }
            }
        }
        val opened = PhoneActionManager.openSmsComposer(ctx, phone, message)
        recordId?.let { CommandHistoryStore.appendStep(context, it, "sms_compose($recipient: ${if (opened) "ok" else "failed"})") }
        finishAndResumeListening(
            if (opened) SpeechLanguageManager.confirmSendMessage(activeLang, recipient, message.ifBlank { null }) else "Could not open SMS app.",
            recordId,
            if (opened) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
        )
        return opened
    }

    private suspend fun handleGmailComposeAction(
        recipient: String,
        subject: String,
        message: String,
        recordId: String?,
    ): Boolean {
        val ctx = context ?: return false
        val email = if (recipient.contains("@")) {
            recipient
        } else {
            when (val res = ContactResolver.findContact(ctx, recipient)) {
                is ContactLookupResult.Found -> res.contact.email
                is ContactLookupResult.MultipleMatches -> {
                    finishAndResumeListening(
                        SpeechLanguageManager.multipleContacts(activeLang, res.matches.map { it.displayName }),
                        recordId,
                        CommandOutcomeStatus.CANCELLED,
                    )
                    return false
                }
                ContactLookupResult.NotFound, ContactLookupResult.PermissionRequired -> null
            }
        }
        val opened = PhoneActionManager.openEmailComposer(ctx, email, subject.ifBlank { null }, message.ifBlank { null })
        recordId?.let { CommandHistoryStore.appendStep(context, it, "gmail_compose($recipient: ${if (opened) "ok" else "failed"})") }
        finishAndResumeListening(
            if (opened) SpeechLanguageManager.confirmSendMessage(activeLang, recipient, message.ifBlank { null }) else "Could not open Gmail.",
            recordId,
            if (opened) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
        )
        return opened
    }

    private suspend fun pauseForConfirmation(
        commandId: String,
        generation: Long,
        prompt: String,
        lastActionText: String,
        recordId: String?,
        stepLog: String,
        spokenText: String = prompt,
    ) {
        val shouldProceed = synchronized(commandLock) {
            if (generation != goalGeneration || activeCommandId != commandId || completedCommandIds.contains(commandId)) {
                false
            } else {
                markCompletedLocked(commandId)
                true
            }
        }
        if (!shouldProceed) return
        NexPilotAccessibilityService.instance?.endCommand(commandId)
        ControlStateHolder.setAwaitingConfirmPrompt(prompt)
        ControlStateHolder.updateLastAction(lastActionText)
        _state.update {
            it.copy(
                status = AgentRunStatus.AwaitingConfirmation(prompt),
                commandState = CommandExecutionState.IDLE,
                activeCommandId = null,
            )
        }
        recordId?.let { id ->
            CommandHistoryStore.appendStep(context, id, stepLog)
            CommandHistoryStore.updateRecord(context, id, outcomeSummary = prompt)
        }
        if (voiceManager != null) {
            voiceManager.speak(spokenText) {
                if (activeCommandId == null) onCycleCompleted?.invoke()
            }
        } else {
            if (activeCommandId == null) onCycleCompleted?.invoke()
        }
    }

    private fun markCompletedLocked(commandId: String) {
        completedCommandIds.add(commandId)
        while (completedCommandIds.size > MAX_COMPLETED_COMMAND_IDS) {
            val it = completedCommandIds.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        if (activeCommandId == commandId) {
            activeCommandId = null
        }
    }

    private suspend fun finishAndResumeListening(
        message: String,
        recordId: String? = activeRecordId,
        status: CommandOutcomeStatus = CommandOutcomeStatus.COMPLETED,
        commandId: String? = activeCommandId,
        generation: Long = goalGeneration,
    ) {
        val completedId = synchronized(commandLock) {
            val id = commandId ?: activeCommandId ?: return
            if (generation != goalGeneration || completedCommandIds.contains(id) || activeCommandId != id) {
                return
            }
            markCompletedLocked(id)
            id
        }
        val completedGeneration = generation
        NexPilotAccessibilityService.instance?.endCommand(completedId)
        val terminalState = if (status == CommandOutcomeStatus.FAILED) {
            CommandExecutionState.FAILED
        } else {
            CommandExecutionState.COMPLETED
        }
        executionGuard.recordState(
            CommandExecutionRecord(
                commandId = completedId,
                recognitionSessionId = activeRecognitionSessionId,
                actionId = "$completedId:done",
                state = terminalState,
                stepIndex = _state.value.recentSteps.size,
                actionStatus = if (status == CommandOutcomeStatus.FAILED) {
                    ActionExecutionStatus.FAILED
                } else {
                    ActionExecutionStatus.SUCCEEDED
                },
                completionResult = message,
            )
        )
        ControlStateHolder.updateLastAction(message)
        _state.update {
            it.copy(
                status = AgentRunStatus.Completed(message),
                commandState = terminalState,
                activeCommandId = null,
            )
        }
        recordId?.let { id ->
            CommandHistoryStore.updateRecord(
                context = context,
                recordId = id,
                outcomeSummary = message,
                status = status,
            )
        }
        if (voiceManager != null) {
            voiceManager.speak(message) {
                val shouldResume = synchronized(commandLock) {
                    activeCommandId == null && goalGeneration == completedGeneration
                }
                if (shouldResume) {
                    _state.update { it.copy(commandState = CommandExecutionState.IDLE) }
                    onCycleCompleted?.invoke()
                }
            }
        } else {
            val shouldResume = synchronized(commandLock) {
                activeCommandId == null && goalGeneration == completedGeneration
            }
            if (shouldResume) {
                _state.update { it.copy(commandState = CommandExecutionState.IDLE) }
                onCycleCompleted?.invoke()
            }
        }
    }

    private fun launchAppOutcome(packageName: String, fallbackName: String? = null): AppLaunchOutcome {
        val ctx = context
        if (ctx != null) {
            val primary = InstalledAppsHelper.launchResolvedApp(ctx, packageName, fallbackName)
            when (primary) {
                is AppLaunchOutcome.Launched -> {
                    ControlStateHolder.updateLastAction("Opened ${primary.appInfo.displayName}")
                    return primary
                }
                is AppLaunchOutcome.InstalledButNotLaunchable,
                is AppLaunchOutcome.UnknownOrUnverified,
                -> return primary
                is AppLaunchOutcome.NotInstalled -> {
                    if (!fallbackName.isNullOrBlank() && !fallbackName.equals(packageName, ignoreCase = true)) {
                        val secondary = InstalledAppsHelper.launchResolvedApp(ctx, fallbackName, fallbackName)
                        if (secondary is AppLaunchOutcome.Launched) {
                            ControlStateHolder.updateLastAction("Opened ${secondary.appInfo.displayName}")
                            return secondary
                        }
                        if (secondary !is AppLaunchOutcome.NotInstalled) return secondary
                    }
                    return primary
                }
            }
        }
        val a11y = NexPilotAccessibilityService.instance
        if (a11y != null) {
            if (a11y.openAppByPackage(packageName)) {
                return AppLaunchOutcome.Launched(
                    InstalledAppInfo(fallbackName ?: packageName, (fallbackName ?: packageName).lowercase(), packageName)
                )
            }
            if (!fallbackName.isNullOrBlank() && a11y.openAppByPackage(fallbackName)) {
                return AppLaunchOutcome.Launched(
                    InstalledAppInfo(fallbackName, fallbackName.lowercase(), packageName)
                )
            }
        }
        return AppLaunchOutcome.UnknownOrUnverified(packageName, fallbackName ?: packageName, "no_context_or_a11y")
    }

    private fun openAppFast(packageName: String, fallbackName: String? = null): Boolean =
        launchAppOutcome(packageName, fallbackName) is AppLaunchOutcome.Launched

    private suspend fun runCloudAgentLoop(
        goal: String,
        recordId: String? = activeRecordId,
        initialRecent: MutableList<String> = mutableListOf(),
        commandId: String,
        generation: Long,
    ) {
        val recent = initialRecent
        var consecutiveSilentWaits = 0
        val submittedSearchQueries = mutableSetOf<String>()
        var lastTapSignature: String? = null
        var lastTapTreeFingerprint = 0
        var repeatedTapSkips = 0
        var lastSpokenStepText: String? = null

        for (step in 1..MAX_STEPS) {
            if (!scope.isActive || !isActiveCommand(commandId, generation)) break

            val a11y = NexPilotAccessibilityService.instance
                ?: run {
                    finishAndResumeListening(
                        message = "Please turn on Accessibility Service to continue.",
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                        commandId = commandId,
                        generation = generation,
                    )
                    return
                }

            val installedApps = InstalledAppsHelper.getCompactInstalledApps(context, limit = 80)
            val uiTree = a11y.dumpUiHierarchyJson()
            val currentPackage = uiTree.optString("packageName")
            val (screenWidth, screenHeight) = a11y.screenDimensions()
            val nodeCount = uiTree.optInt("nodeCount", 0)
            val treeFingerprint = uiTree.toString().hashCode()
            val shouldIncludeScreenshot =
                nodeCount < SPARSE_NODE_THRESHOLD || treeFingerprint == lastTreeFingerprint
            lastTreeFingerprint = treeFingerprint

            val screenshotBase64 = if (shouldIncludeScreenshot) {
                runCatching { screenshotProvider?.invoke() }.getOrNull()
            } else {
                null
            }
            if (!isActiveCommand(commandId, generation)) return

            _state.update {
                it.copy(
                    status = AgentRunStatus.Running(step = step, message = "Working on it..."),
                    commandState = CommandExecutionState.PROCESSING,
                    recentSteps = recent.toList(),
                )
            }

            val outcome = agentClient.requestStepOutcome(
                AgentStepRequest(
                    userGoal = goal,
                    currentPackage = currentPackage,
                    installedApps = installedApps,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    uiElementsJson = uiTree,
                    recentSteps = recent.toList(),
                    screenshotBase64 = screenshotBase64,
                    commandId = commandId,
                    stepIndex = step,
                )
            )
            if (!isActiveCommand(commandId, generation)) return

            val decision = when (outcome) {
                is AgentDecisionOutcome.Success -> outcome.decision
                is AgentDecisionOutcome.Failure -> {
                    val err = outcome.error
                    ControlStateHolder.dispatchErrorVisual()
                    recordId?.let { id ->
                        CommandHistoryStore.appendStep(
                            context,
                            id,
                            "backend_error(${err.code}${err.httpStatus?.let { " http=$it" } ?: ""} req=${err.requestId.take(8)})",
                        )
                    }
                    finishAndResumeListening(
                        message = localizedBackendErrorMessage(err),
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                    )
                    return
                }
            }

            if (decision.retryHint) {
                consecutiveSilentWaits += 1
                if (consecutiveSilentWaits >= MAX_SILENT_WAITS) {
                    ControlStateHolder.dispatchErrorVisual()
                    finishAndResumeListening(
                        message = SpeechLanguageManager.providerUnavailable(activeLang),
                        recordId = recordId,
                        status = CommandOutcomeStatus.FAILED,
                    )
                    return
                }
                delay(SILENT_WAIT_MS)
                continue
            }

            consecutiveSilentWaits = 0
            val action = decision.action

            // Client-side safety & approval binding check
            when (val safety = SensitiveActionGuard.evaluate(
                currentPackage = currentPackage,
                uiTree = uiTree,
                action = action,
                recentTypedText = lastTypedText,
                approvedKeys = approvedBindingKeys,
            )) {
                is SafetyCheckOutcome.PauseForSecurityScreen -> {
                    finishAndResumeListening(
                        message = safety.userMessage,
                        recordId = recordId,
                        status = CommandOutcomeStatus.CANCELLED,
                    )
                    return
                }

                is SafetyCheckOutcome.RequireApproval -> {
                    pendingConfirmation = PendingConfirmation(
                        commandId = commandId,
                        recordId = recordId,
                        goal = goal,
                        recentSteps = recent.toMutableList(),
                        prompt = safety.prompt,
                        bindingKey = safety.bindingKey,
                    )
                    val spokenConfirm = decision.speakText?.takeIf { it.isNotBlank() } ?: safety.prompt
                    pauseForConfirmation(
                        commandId = commandId,
                        generation = generation,
                        prompt = safety.prompt,
                        lastActionText = "Confirmation needed",
                        recordId = recordId,
                        stepLog = "confirm_required: ${safety.prompt}",
                        spokenText = spokenConfirm,
                    )
                    return
                }

                SafetyCheckOutcome.Allow -> Unit
            }

            if (action is AgentAction.Type) {
                lastTypedText = action.text
            }

            // Duplicate search / repeated tap protection inside the same commandId
            val normalizedSearchKey = if (action is AgentAction.Type && action.submit) {
                action.text.trim().lowercase()
            } else {
                null
            }
            if (normalizedSearchKey != null && submittedSearchQueries.contains(normalizedSearchKey)) {
                recent.add("skipped_duplicate_search($normalizedSearchKey)")
                val queryLabel = (action as? AgentAction.Type)?.text ?: normalizedSearchKey
                finishAndResumeListening(
                    message = SpeechLanguageManager.searchResultsReady(activeLang, queryLabel),
                    recordId = recordId,
                    status = CommandOutcomeStatus.COMPLETED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }

            val tapSig = if (action is AgentAction.Tap) {
                action.nodeId ?: "${(action.x / 20f).toInt()},${(action.y / 20f).toInt()}"
            } else {
                null
            }
            if (tapSig != null && tapSig == lastTapSignature && treeFingerprint == lastTapTreeFingerprint) {
                repeatedTapSkips += 1
                recent.add("skipped_duplicate_tap($tapSig)")
                if (repeatedTapSkips >= 2) {
                    finishAndResumeListening(
                        message = SpeechLanguageManager.done(activeLang),
                        recordId = recordId,
                        status = CommandOutcomeStatus.COMPLETED,
                        commandId = commandId,
                        generation = generation,
                    )
                    return
                }
                delay(SILENT_WAIT_MS)
                continue
            }
            repeatedTapSkips = 0

            // Guard non-idempotent actions even when screen trees change (e.g. Chrome tab counter 1 -> 2,
            // or a single-scroll goal accidentally falling through to the cloud loop).
            val actionId = "$commandId:step_$step:${action::class.simpleName.orEmpty()}"
            val isScrollAction = action is AgentAction.ScrollDown || action is AgentAction.ScrollUp
            val isSingleScrollGoal = isSingleScrollIntent(goal)
            val nonIdempotentKey = when (action) {
                is AgentAction.CreateFile -> "non_idempotent:create_file:${action.fileName.lowercase()}"
                is AgentAction.PlayStoreInstall -> "non_idempotent:install:${action.appName.lowercase()}"
                is AgentAction.DownloadSfx -> "non_idempotent:download:${action.fileName.lowercase()}"
                is AgentAction.SmsCompose -> "non_idempotent:sms:${action.recipient.lowercase()}"
                is AgentAction.GmailCompose -> "non_idempotent:email:${action.recipient.lowercase()}"
                is AgentAction.CallContact -> "non_idempotent:call:${action.recipient.lowercase()}"
                is AgentAction.ScrollDown -> if (isSingleScrollGoal) "non_idempotent:scroll_single:down" else null
                is AgentAction.ScrollUp -> if (isSingleScrollGoal) "non_idempotent:scroll_single:up" else null
                is AgentAction.Tap -> {
                    val (_, _, parsedNodes) = ScreenElementAnalyzer.parseHierarchy(uiTree)
                    val target = parsedNodes.firstOrNull { it.nodeId == action.nodeId }
                    ActionExecutionGuard.classifyNonIdempotentTap(
                        currentPackage = currentPackage,
                        reason = action.reason,
                        nodeLabel = target?.bestLabel.orEmpty(),
                        resourceId = target?.resourceId.orEmpty(),
                    )
                }
                else -> null
            }
            if (nonIdempotentKey != null && !executionGuard.tryStartAction(
                    commandId = commandId,
                    actionId = actionId,
                    idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                    nonIdempotentKey = nonIdempotentKey,
                )
            ) {
                recent.add("skipped_non_idempotent_repeat($nonIdempotentKey)")
                finishAndResumeListening(
                    message = when {
                        nonIdempotentKey.contains("create_new_tab") -> SpeechLanguageManager.newTabCreated(activeLang)
                        nonIdempotentKey.contains("scroll_single:down") -> SpeechLanguageManager.scrolled(activeLang, down = true)
                        nonIdempotentKey.contains("scroll_single:up") -> SpeechLanguageManager.scrolled(activeLang, down = false)
                        else -> SpeechLanguageManager.done(activeLang)
                    },
                    recordId = recordId,
                    status = CommandOutcomeStatus.COMPLETED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }

            if (!isActiveCommand(commandId, generation)) return
            _state.update { it.copy(commandState = CommandExecutionState.EXECUTING) }

            if (action !is AgentAction.Done && action !is AgentAction.ConfirmRequired) {
                val speakable = decision.speakText?.trim().orEmpty()
                if (speakable.isNotEmpty() &&
                    !speakable.equals(lastSpokenStepText, ignoreCase = true) &&
                    executionGuard.tryMarkProgressSpoken(commandId, speakable)
                ) {
                    lastSpokenStepText = speakable
                    voiceManager?.speak(speakable)
                }
            }

            val actionSucceeded = executeVerifiedAction(a11y, action, commandId)
            if (nonIdempotentKey != null) {
                executionGuard.markActionStatus(
                    commandId = commandId,
                    actionId = actionId,
                    status = if (actionSucceeded) ActionExecutionStatus.SUCCEEDED else ActionExecutionStatus.UNKNOWN,
                )
            }
            if (!isActiveCommand(commandId, generation)) return

            if (actionSucceeded && normalizedSearchKey != null) {
                submittedSearchQueries.add(normalizedSearchKey)
            }
            if (actionSucceeded && tapSig != null) {
                lastTapSignature = tapSig
                lastTapTreeFingerprint = treeFingerprint
            } else if (action !is AgentAction.Wait) {
                lastTapSignature = null
            }

            val stepSummary = "${describeAction(action)} (${if (actionSucceeded) "ok" else "failed"})"
            recent.add(stepSummary)
            if (recent.size > MAX_RECENT_HISTORY) {
                recent.removeAt(0)
            }
            recordId?.let { CommandHistoryStore.appendStep(context, it, stepSummary) }

            if (action is AgentAction.Done) {
                val summaryText = action.summary
                val spokenDone = decision.speakText?.takeIf { it.isNotBlank() }
                    ?: "${summaryText.trimEnd('.')}. Anything else?"
                finishAndResumeListening(
                    message = spokenDone,
                    recordId = recordId,
                    status = if (action.verified) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }

            if (isScrollAction && isSingleScrollGoal) {
                val scrolledDown = action is AgentAction.ScrollDown
                finishAndResumeListening(
                    message = if (actionSucceeded) {
                        SpeechLanguageManager.scrolled(activeLang, down = scrolledDown)
                    } else {
                        SpeechLanguageManager.scrollNoChange(activeLang, down = scrolledDown)
                    },
                    recordId = recordId,
                    status = if (actionSucceeded) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                    commandId = commandId,
                    generation = generation,
                )
                return
            }

            if (action is AgentAction.PhotoAdjust ||
                action is AgentAction.VideoEdit ||
                action is AgentAction.MapsSearch ||
                action is AgentAction.SmsCompose ||
                action is AgentAction.GmailCompose ||
                action is AgentAction.CallContact
            ) {
                return
            }
        }

        finishAndResumeListening("Reached maximum steps for this task.", recordId, CommandOutcomeStatus.FAILED)
    }

    internal fun isSingleScrollIntent(goal: String): Boolean {
        val lower = goal.lowercase().trim()
        val hasScrollWord = lower.contains("scroll") || lower.contains("స్క్రోల్") ||
            lower.contains("జరుపు") || lower.contains("स्क्रॉल") || lower.contains("खिसकाओ")
        val hasOtherTask = Regex("\\b(and|then|search|find|play|open|tap|click|select|message|send|call|install|until)\\b")
            .containsMatchIn(lower) ||
            lower.contains("సెర్చ్") || lower.contains("ప్లే") || lower.contains("ఓపెన్") || lower.contains("క్లిక్")
        return hasScrollWord && !hasOtherTask
    }

    private suspend fun executeVerifiedAction(
        a11y: NexPilotAccessibilityService,
        action: AgentAction,
        commandId: String,
    ): Boolean {
        return when (action) {
            is AgentAction.Tap -> {
                ControlStateHolder.updateLastAction(describeAction(action))
                a11y.performTap(action.x, action.y, action.nodeId, commandId).also {
                    delay(POST_ACTION_SETTLE_MS)
                }
            }

            is AgentAction.LongPress -> {
                a11y.performLongPress(action.x, action.y, action.durationMs, action.nodeId, commandId).also {
                    delay(POST_ACTION_SETTLE_MS)
                }
            }

            is AgentAction.Type -> {
                a11y.typeAndSearch(
                    nodeId = action.nodeId,
                    x = action.x,
                    y = action.y,
                    text = action.text,
                    submit = action.submit,
                    commandId = commandId,
                ).also {
                    delay(POST_ACTION_SETTLE_MS)
                }
            }

            is AgentAction.ScrollDown -> {
                ControlStateHolder.updateLastAction("Scroll down")
                a11y.scrollDown(commandId).also { delay(POST_ACTION_SETTLE_MS) }
            }

            is AgentAction.ScrollUp -> {
                ControlStateHolder.updateLastAction("Scroll up")
                a11y.scrollUp(commandId).also { delay(POST_ACTION_SETTLE_MS) }
            }

            is AgentAction.Swipe -> {
                a11y.performSwipe(action.x1, action.y1, action.x2, action.y2, action.durationMs, commandId = commandId).also {
                    delay(POST_ACTION_SETTLE_MS)
                }
            }

            is AgentAction.OpenApp -> {
                openAppFast(action.packageName, action.appName).also {
                    delay(APP_LAUNCH_SETTLE_MS)
                }
            }

            is AgentAction.Back -> a11y.pressBack().also { delay(POST_ACTION_SETTLE_MS) }
            is AgentAction.Home -> a11y.pressHome().also { delay(POST_ACTION_SETTLE_MS) }

            is AgentAction.Wait -> {
                ControlStateHolder.updateLastAction("Waiting...")
                delay(action.durationMs.coerceAtMost(2_500L))
                true
            }

            is AgentAction.CreateFile -> {
                val ctx = context ?: return false
                val res = if (action.isSrt) {
                    val lines = action.content.split("\n").filter { it.isNotBlank() }
                    NexPilotFileWorkspace.createSrtSubtitleFile(ctx, action.fileName, lines)
                } else {
                    NexPilotFileWorkspace.createTextFile(ctx, action.fileName, action.content)
                }
                val entry = res.getOrNull()
                if (entry != null) {
                    ControlStateHolder.updateLastAction("Saved ${entry.name}")
                }
                delay(POST_ACTION_SETTLE_MS)
                entry != null
            }

            is AgentAction.DownloadSfx -> {
                val ctx = context ?: return false
                val downloaded = NexPilotFileWorkspace.downloadAudioResource(ctx, action.url, action.fileName).getOrNull()
                val ok = if (downloaded != null) {
                    ControlStateHolder.updateLastAction("Downloaded ${downloaded.name}")
                    if (!action.targetEditorPackage.isNullOrBlank()) {
                        NexPilotFileWorkspace.importFileIntoEditor(ctx, downloaded, action.targetEditorPackage)
                    }
                    true
                } else {
                    NexPilotFileWorkspace.openGoogleSfxSearch(ctx, action.fileName.substringBeforeLast('.'))
                    false
                }
                delay(APP_LAUNCH_SETTLE_MS)
                ok
            }

            is AgentAction.ImportToEditor -> {
                val ctx = context ?: return false
                val files = NexPilotFileWorkspace.listRecentFiles(ctx, limit = 15)
                val match = if (!action.fileName.isNullOrBlank()) {
                    files.firstOrNull { it.name.equals(action.fileName, ignoreCase = true) }
                        ?: files.firstOrNull()
                } else {
                    files.firstOrNull()
                }
                val imported = match != null && NexPilotFileWorkspace.importFileIntoEditor(ctx, match, action.targetEditorPackage)
                if (imported && match != null) {
                    ControlStateHolder.updateLastAction("Imported ${match.name}")
                }
                delay(APP_LAUNCH_SETTLE_MS)
                imported
            }

            is AgentAction.CheckDownloads -> {
                val ok = context?.let { NexPilotFileWorkspace.openDownloadsViewer(it) } == true
                delay(APP_LAUNCH_SETTLE_MS)
                ok
            }

            is AgentAction.SearchSfx -> {
                val ok = context?.let { NexPilotFileWorkspace.openGoogleSfxSearch(it, action.query) } == true
                delay(APP_LAUNCH_SETTLE_MS)
                ok
            }

            is AgentAction.PhotoAdjust -> handlePhotoEditAction(
                options = PhotoEditOptions(
                    brightness = action.brightness,
                    contrast = action.contrast,
                    saturation = action.saturation,
                    exposure = action.exposure,
                    rotateDegrees = action.rotateDegrees,
                    flipHorizontal = action.flipHorizontal,
                    cropSquare = action.cropSquare,
                    aspectRatio = action.aspectRatio,
                    filter = PhotoEditingEngine.parseFilter(action.filter),
                    overlayText = action.overlayText,
                ),
                recordId = activeRecordId,
            )

            is AgentAction.VideoEdit -> handleVideoEditAction(
                trimStartMs = action.trimStartMs,
                trimEndMs = action.trimEndMs,
                removeAudio = action.removeAudio,
                rotationDegrees = action.rotationDegrees,
                targetHeightPx = action.targetHeightPx,
                recordId = activeRecordId,
            )

            is AgentAction.PlayStoreInstall -> {
                val ctx = context ?: return false
                val ok = PlayStoreInstaller.openListingOrSearch(ctx, action.appName)
                delay(APP_LAUNCH_SETTLE_MS)
                ok
            }

            is AgentAction.MapsSearch -> {
                val ctx = context ?: return false
                val ok = if (action.startNavigation) {
                    MapsAutomation.startNavigation(ctx, action.query)
                } else {
                    MapsAutomation.openSearch(ctx, action.query)
                }
                finishAndResumeListening(
                    if (ok) SpeechLanguageManager.mapsOpened(activeLang, action.query, action.startNavigation) else "Could not open Google Maps.",
                    activeRecordId,
                    if (ok) CommandOutcomeStatus.COMPLETED else CommandOutcomeStatus.FAILED,
                )
                ok
            }

            is AgentAction.SmsCompose -> handleSmsComposeAction(action.recipient, action.messageText, activeRecordId)

            is AgentAction.GmailCompose -> handleGmailComposeAction(action.recipient, action.subject, action.messageText, activeRecordId)

            is AgentAction.CallContact -> handleCallContactAction(action.recipient, activeRecordId)

            is AgentAction.ConfirmRequired, is AgentAction.Done -> true
        }
    }

    private fun localizedBackendErrorMessage(error: BackendError): String = when (error.code) {
        BackendErrorCode.CONFIGURATION_MISSING ->
            SpeechLanguageManager.configMissing(activeLang, error.missingConfigKey)

        BackendErrorCode.FIREBASE_AUTH_REQUIRED,
        BackendErrorCode.INVALID_FIREBASE_TOKEN ->
            SpeechLanguageManager.sessionExpired(activeLang)

        BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED ->
            SpeechLanguageManager.functionNotDeployed(activeLang)

        BackendErrorCode.PROVIDER_QUOTA_EXCEEDED ->
            SpeechLanguageManager.quotaExceeded(activeLang)

        BackendErrorCode.RATE_LIMITED ->
            SpeechLanguageManager.rateLimited(activeLang)

        BackendErrorCode.SERVER_TIMEOUT,
        BackendErrorCode.CONNECTION_TIMEOUT,
        BackendErrorCode.RESPONSE_TIMEOUT ->
            SpeechLanguageManager.serverTimeout(activeLang)

        BackendErrorCode.INVALID_AI_RESPONSE,
        BackendErrorCode.INVALID_ACTION_JSON ->
            SpeechLanguageManager.invalidResponse(activeLang)

        BackendErrorCode.NO_INTERNET,
        BackendErrorCode.DNS_FAILURE ->
            SpeechLanguageManager.backendUnavailable(activeLang)

        BackendErrorCode.PROVIDER_UNAVAILABLE ->
            SpeechLanguageManager.providerUnavailable(activeLang)

        BackendErrorCode.SUPABASE_HTTP_ERROR ->
            if (error.httpStatus == 403) {
                SpeechLanguageManager.accessDenied(activeLang)
            } else {
                SpeechLanguageManager.serverError(activeLang, error.httpStatus)
            }

        BackendErrorCode.UNKNOWN_BACKEND_ERROR ->
            SpeechLanguageManager.serverError(activeLang, error.httpStatus)
    }

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        voiceManager?.speak(text, onDone)
    }

    fun stop() {
        val prevCommandId: String?
        synchronized(commandLock) {
            goalGeneration += 1
            prevCommandId = activeCommandId
            activeCommandId = null
        }
        prevCommandId?.let { NexPilotAccessibilityService.instance?.endCommand(it) }
        loopJob?.cancel()
        loopJob = null
        pendingConfirmation = null
        approvedBindingKeys.clear()
        lastTypedText = null
        activeRecordId = null
        ControlStateHolder.setAwaitingConfirmPrompt(null)
        voiceManager?.stop()
        _state.update {
            if (it.status is AgentRunStatus.Running || it.status is AgentRunStatus.AwaitingConfirmation) {
                it.copy(
                    status = AgentRunStatus.Idle,
                    commandState = CommandExecutionState.IDLE,
                    activeCommandId = null,
                )
            } else {
                it.copy(commandState = CommandExecutionState.IDLE, activeCommandId = null)
            }
        }
    }

    private fun describeAction(action: AgentAction): String = when (action) {
        is AgentAction.Tap -> "tap(${action.x.toInt()},${action.y.toInt()}) ${action.reason}".trim()
        is AgentAction.LongPress -> "long_press(${action.x.toInt()},${action.y.toInt()}) ${action.reason}".trim()
        is AgentAction.Type -> "type_and_search(${action.text.length} chars) ${action.reason}".trim()
        is AgentAction.ScrollDown -> "scroll_down ${action.reason}".trim()
        is AgentAction.ScrollUp -> "scroll_up ${action.reason}".trim()
        is AgentAction.Swipe -> "swipe(${action.x1.toInt()},${action.y1.toInt()}->${action.x2.toInt()},${action.y2.toInt()})"
        is AgentAction.OpenApp -> "open_app(${action.packageName})"
        is AgentAction.Back -> "back"
        is AgentAction.Home -> "home"
        is AgentAction.Wait -> "wait"
        is AgentAction.CreateFile -> "create_file(${action.fileName})"
        is AgentAction.DownloadSfx -> "download_sfx(${action.fileName})"
        is AgentAction.ImportToEditor -> "import_to_editor(${action.targetEditorPackage ?: "chooser"})"
        is AgentAction.CheckDownloads -> "check_downloads"
        is AgentAction.SearchSfx -> "search_sfx(${action.query})"
        is AgentAction.PhotoAdjust -> "photo_adjust"
        is AgentAction.VideoEdit -> "video_edit(${action.trimStartMs}ms)"
        is AgentAction.PlayStoreInstall -> "play_store_install(${action.appName})"
        is AgentAction.MapsSearch -> "maps_search(${action.query})"
        is AgentAction.SmsCompose -> "sms_compose(${action.recipient})"
        is AgentAction.GmailCompose -> "gmail_compose(${action.recipient})"
        is AgentAction.CallContact -> "call_contact(${action.recipient})"
        is AgentAction.ConfirmRequired -> "confirm_required: ${action.prompt}"
        is AgentAction.Done -> "done: ${action.summary}"
    }

    companion object {
        private const val MAX_STEPS = 20
        private const val MAX_RECENT_HISTORY = 8
        private const val SPARSE_NODE_THRESHOLD = 5
        private const val POST_ACTION_SETTLE_MS = 160L
        private const val APP_LAUNCH_SETTLE_MS = 400L
        private const val MAX_SILENT_WAITS = 3
        private const val SILENT_WAIT_MS = 350L
        private const val MAX_COMPLETED_COMMAND_IDS = 64
    }
}
