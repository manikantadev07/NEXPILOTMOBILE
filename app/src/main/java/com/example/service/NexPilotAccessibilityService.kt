package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.control.ControlStateHolder
import com.example.control.InstalledAppsHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class NexPilotAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NexPilotAccessibilityService? = null
            private set

        private const val TAG = "NexPilotExec"
        private const val MAX_TREE_NODES = 180
        private const val CURSOR_GLIDE_MS = 300L
        private const val TAP_STROKE_MS = 60L
        private const val FOCUS_WAIT_MS = 350L
        private const val SUBMIT_WAIT_MS = 200L
        private const val SCROLL_SETTLE_WAIT_MS = 360L

        private val SUBMIT_BUTTON_KEYWORDS = listOf(
            "search", "go", "send", "submit", "enter", "done", "next",
            "magnify", "query", "voice_search_submit",
        )
        private val SUBMIT_RESOURCE_ID_HINTS = listOf(
            "search_go_btn", "search_badge", "search_button", "ime_search",
            "send", "submit", "btn_send", "send_button", "action_search",
        )
    }

    data class ScrollActionResult(
        val dispatched: Boolean,
        val mode: String,
        val screenChanged: Boolean,
    )

    private val nodeCache = ConcurrentHashMap<String, AccessibilityNodeInfo>()
    private val gestureMutex = Mutex()
    private val scrollMutex = Mutex()

    @Volatile
    private var activeCommandId: String? = null

    fun beginCommand(commandId: String) {
        activeCommandId = commandId
    }

    fun endCommand(commandId: String) {
        if (activeCommandId == commandId) {
            activeCommandId = null
        }
    }

    private fun isCommandActive(commandId: String?): Boolean {
        if (commandId == null) return true
        return activeCommandId == commandId
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ControlStateHolder.setAccessibilityConnected(true)
    }

    @Volatile
    var lastAccessibilityEventMs: Long = 0L
        private set

    @Volatile
    var lastAccessibilityEventType: Int = 0
        private set

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Passive only: never restart an agent plan or execute an action from accessibility events.
        lastAccessibilityEventMs = System.currentTimeMillis()
        if (event != null) {
            lastAccessibilityEventType = event.eventType
        }
    }

    override fun onInterrupt() {
        // No continuous feedback to interrupt.
    }

    override fun onDestroy() {
        activeCommandId = null
        nodeCache.clear()
        if (instance === this) {
            instance = null
        }
        ControlStateHolder.setAccessibilityConnected(false)
        super.onDestroy()
    }

    fun screenDimensions(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    private fun clampPoint(x: Float, y: Float): Pair<Float, Float>? {
        if (!x.isFinite() || !y.isFinite()) return null
        val (w, h) = screenDimensions()
        val cx = x.coerceIn(1f, (w - 1).toFloat())
        val cy = y.coerceIn(1f, (h - 1).toFloat())
        return cx to cy
    }

    fun currentForegroundPackage(): String =
        rootInActiveWindow?.packageName?.toString().orEmpty()

    fun isMediaAudioActive(): Boolean = runCatching {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager?.isMusicActive == true
    }.getOrDefault(false)

    fun dumpUiHierarchyJson(): JSONObject {
        val root = rootInActiveWindow
        val elements = JSONArray()
        val counter = intArrayOf(0)
        nodeCache.clear()
        if (root != null) {
            collectNodes(root, elements, counter, depth = 0, clickableAncestorId = null)
        }
        val (w, h) = screenDimensions()
        return JSONObject().apply {
            put("packageName", root?.packageName?.toString() ?: "")
            put("screenWidth", w)
            put("screenHeight", h)
            put("nodeCount", elements.length())
            put("nodes", elements)
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        out: JSONArray,
        counter: IntArray,
        depth: Int,
        clickableAncestorId: String?,
    ) {
        if (counter[0] >= MAX_TREE_NODES || depth > 26) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val text = node.text?.toString()?.trim().orEmpty()
        val contentDesc = node.contentDescription?.toString()?.trim().orEmpty()
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val isInteractive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
        val hasLabel = text.isNotEmpty() || contentDesc.isNotEmpty() || hintText.isNotEmpty()

        var nextClickableAncestor = clickableAncestorId
        if ((isInteractive || hasLabel) && !rect.isEmpty && node.isVisibleToUser) {
            counter[0] += 1
            val nodeId = "node_${counter[0]}"
            nodeCache[nodeId] = node
            if (node.isClickable) {
                nextClickableAncestor = nodeId
            }
            out.put(
                JSONObject().apply {
                    put("node_id", nodeId)
                    put("index", counter[0])
                    put("class", node.className?.toString().orEmpty())
                    if (text.isNotEmpty()) put("text", text.take(240))
                    if (contentDesc.isNotEmpty()) put("contentDescription", contentDesc.take(240))
                    if (hintText.isNotEmpty()) put("hint", hintText.take(120))
                    node.viewIdResourceName?.let { if (it.isNotBlank()) put("resourceId", it) }
                    put("clickable", node.isClickable)
                    if (!clickableAncestorId.isNullOrBlank()) {
                        put("clickableAncestorId", clickableAncestorId)
                    }
                    put("editable", node.isEditable)
                    put("scrollable", node.isScrollable)
                    if (node.isPassword) put("password", true)
                    put("bounds", JSONObject().apply {
                        put("left", rect.left)
                        put("top", rect.top)
                        put("right", rect.right)
                        put("bottom", rect.bottom)
                    })
                    put("center", JSONObject().apply {
                        put("x", rect.centerX())
                        put("y", rect.centerY())
                    })
                }
            )
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodes(child, out, counter, depth + 1, nextClickableAncestor)
        }
    }

    private fun resolveNodeCenter(node: AccessibilityNodeInfo?): Pair<Float, Float>? {
        if (node == null) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) return null
        return clampPoint(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun findNodeById(nodeId: String?): AccessibilityNodeInfo? {
        if (nodeId.isNullOrBlank()) return null
        val cached = nodeCache[nodeId] ?: return null
        val refreshed = runCatching { cached.refresh() }.getOrDefault(false)
        if (!refreshed) {
            nodeCache.remove(nodeId)
            return null
        }
        return cached
    }

    suspend fun performTap(
        x: Float,
        y: Float,
        nodeId: String? = null,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val targetNode = findNodeById(nodeId)
        val nodeCenter = resolveNodeCenter(targetNode)
        val coords = nodeCenter ?: if (x > 0f || y > 0f) clampPoint(x, y) else null
        val (tx, ty) = coords ?: return false

        // 1. Animate floating Cursor #12 smoothly to (tx, ty) and WAIT for true arrival callback
        val seq = ControlStateHolder.dispatchTapVisual(tx, ty, CURSOR_GLIDE_MS)
        ControlStateHolder.awaitCursorArrival(seq, timeoutMs = CURSOR_GLIDE_MS + 180L)
        if (!isCommandActive(commandId)) return false

        // 2. Dispatch real touch gesture cleanly
        val path = Path().apply { moveTo(tx, ty) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_STROKE_MS)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val gestureDispatched = dispatchGestureAsync(gesture, commandId)
        if (gestureDispatched) return true
        if (!isCommandActive(commandId)) return false

        // 3. Fallback to node.performAction(ACTION_CLICK) if node_id is available
        if (targetNode != null && clickNodeOrAncestor(targetNode)) {
            return true
        }
        ControlStateHolder.dispatchErrorVisual()
        return false
    }

    /**
     * Prefers accessibility-based node click (including clickable parent lookup) over blind coordinates.
     * Falls back to validated coordinate gesture inside refreshed bounds only if ACTION_CLICK fails.
     */
    suspend fun clickNodePreferAccessibility(
        nodeId: String?,
        fallbackX: Float,
        fallbackY: Float,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val targetNode = findNodeById(nodeId)
        val center = resolveNodeCenter(targetNode) ?: if (fallbackX > 0f || fallbackY > 0f) {
            clampPoint(fallbackX, fallbackY)
        } else {
            null
        }
        if (center != null) {
            val seq = ControlStateHolder.dispatchTapVisual(center.first, center.second, CURSOR_GLIDE_MS)
            ControlStateHolder.awaitCursorArrival(seq, timeoutMs = CURSOR_GLIDE_MS + 180L)
            if (!isCommandActive(commandId)) return false
        }
        if (targetNode != null && clickNodeOrAncestor(targetNode)) {
            return true
        }
        if (center != null && isCommandActive(commandId)) {
            val path = Path().apply { moveTo(center.first, center.second) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_STROKE_MS)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            if (dispatchGestureAsync(gesture, commandId)) return true
        }
        if (isCommandActive(commandId)) ControlStateHolder.dispatchErrorVisual()
        return false
    }

    private fun clickNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 6) {
            if (current.isClickable && current.isVisibleToUser) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            current = current.parent
            hops += 1
        }
        return false
    }

    suspend fun performDoubleTap(x: Float, y: Float, commandId: String? = null): Boolean {
        if (!isCommandActive(commandId)) return false
        val (tx, ty) = clampPoint(x, y) ?: return false
        val seq = ControlStateHolder.dispatchTapVisual(tx, ty, CURSOR_GLIDE_MS)
        ControlStateHolder.awaitCursorArrival(seq, timeoutMs = CURSOR_GLIDE_MS + 180L)
        if (!isCommandActive(commandId)) return false
        ControlStateHolder.updateLastAction("Double tap (${tx.toInt()}, ${ty.toInt()})")
        val first = GestureDescription.StrokeDescription(Path().apply { moveTo(tx, ty) }, 0L, 45L)
        val second = GestureDescription.StrokeDescription(Path().apply { moveTo(tx, ty) }, 95L, 45L)
        val gesture = GestureDescription.Builder()
            .addStroke(first)
            .addStroke(second)
            .build()
        val ok = dispatchGestureAsync(gesture, commandId)
        if (!ok && isCommandActive(commandId)) ControlStateHolder.dispatchErrorVisual()
        return ok
    }

    suspend fun performLongPress(
        x: Float,
        y: Float,
        durationMs: Long = 650L,
        nodeId: String? = null,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val targetNode = findNodeById(nodeId)
        val coords = resolveNodeCenter(targetNode) ?: if (x > 0f || y > 0f) clampPoint(x, y) else null
        val (tx, ty) = coords ?: return false
        val safeDuration = durationMs.coerceIn(350L, 2500L)
        val seq = ControlStateHolder.dispatchTapVisual(tx, ty, CURSOR_GLIDE_MS)
        ControlStateHolder.awaitCursorArrival(seq, timeoutMs = CURSOR_GLIDE_MS + 180L)
        if (!isCommandActive(commandId)) return false
        ControlStateHolder.updateLastAction("Long press (${tx.toInt()}, ${ty.toInt()})")
        val path = Path().apply { moveTo(tx, ty) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val gestureOk = dispatchGestureAsync(gesture, commandId)
        if (gestureOk) return true
        if (!isCommandActive(commandId)) return false
        if (targetNode != null && targetNode.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            return true
        }
        ControlStateHolder.dispatchErrorVisual()
        return false
    }

    /**
     * Executes EXACTLY ONE bounded scroll action and verifies whether the screen changed.
     * - For [isSmall] == true (e.g., "scroll a little down"): uses ONE short vertical gesture only.
     * - For normal scroll: prefers ONE AccessibilityNodeInfo.ACTION_SCROLL_FORWARD/BACKWARD on the
     *   best vertical scrollable container (skipping horizontal chip strips); falls back to ONE
     *   bounded gesture ONLY if no suitable scrollable node exists or performAction returns false.
     * - Never loops or retries automatically.
     */
    suspend fun executeBoundedScroll(
        down: Boolean,
        isSmall: Boolean = false,
        commandId: String? = null,
        actionId: String? = null,
    ): ScrollActionResult = scrollMutex.withLock {
        if (!isCommandActive(commandId)) {
            return@withLock ScrollActionResult(dispatched = false, mode = "CANCELLED", screenChanged = false)
        }
        val beforeFingerprint = runCatching { dumpUiHierarchyJson().toString().hashCode() }.getOrDefault(0)
        val (w, h) = screenDimensions()
        val x = w * 0.50f
        val mode: String
        val dispatched: Boolean

        if (isSmall) {
            mode = "SMALL_GESTURE"
            val startY = if (down) h * 0.60f else h * 0.42f
            val endY = if (down) h * 0.42f else h * 0.60f
            dispatched = performSwipe(
                x, startY, x, endY,
                durationMs = 260L,
                emitErrorOnFailure = false,
                commandId = commandId,
            )
        } else {
            val actionConst = if (down) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            val scrollable = rootInActiveWindow?.let { findBestVerticalScrollable(it, h, actionConst) }
            val nodeScrolled = scrollable?.performAction(actionConst) == true
            if (nodeScrolled) {
                mode = "NODE_ACTION"
                dispatched = true
            } else if (isCommandActive(commandId)) {
                mode = "FULL_GESTURE"
                val startY = if (down) h * 0.72f else h * 0.30f
                val endY = if (down) h * 0.30f else h * 0.72f
                dispatched = performSwipe(
                    x, startY, x, endY,
                    durationMs = 280L,
                    emitErrorOnFailure = false,
                    commandId = commandId,
                )
            } else {
                mode = "CANCELLED"
                dispatched = false
            }
        }

        if (!dispatched) {
            if (isCommandActive(commandId)) ControlStateHolder.dispatchErrorVisual()
            runCatching {
                Log.d(TAG, "scroll cmd=$commandId action=$actionId down=$down small=$isSmall mode=$mode dispatched=false changed=false")
            }
            return@withLock ScrollActionResult(dispatched = false, mode = mode, screenChanged = false)
        }

        delay(SCROLL_SETTLE_WAIT_MS)
        val afterFingerprint = runCatching { dumpUiHierarchyJson().toString().hashCode() }.getOrDefault(beforeFingerprint)
        val screenChanged = afterFingerprint != beforeFingerprint
        runCatching {
            Log.d(TAG, "scroll cmd=$commandId action=$actionId down=$down small=$isSmall mode=$mode dispatched=true changed=$screenChanged")
        }
        ScrollActionResult(dispatched = true, mode = mode, screenChanged = screenChanged)
    }

    /**
     * Scroll down once (backward-compatible wrapper).
     */
    suspend fun scrollDown(commandId: String? = null, isSmall: Boolean = false): Boolean =
        executeBoundedScroll(down = true, isSmall = isSmall, commandId = commandId).dispatched

    /**
     * Scroll up once (backward-compatible wrapper).
     */
    suspend fun scrollUp(commandId: String? = null, isSmall: Boolean = false): Boolean =
        executeBoundedScroll(down = false, isSmall = isSmall, commandId = commandId).dispatched

    private fun findBestVerticalScrollable(
        root: AccessibilityNodeInfo,
        screenHeight: Int,
        actionId: Int,
    ): AccessibilityNodeInfo? {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        collectScrollableNodes(root, candidates, depth = 0)
        val minHeight = (screenHeight * 0.30f).toInt().coerceAtLeast(180)
        return candidates
            .filter { node ->
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val supportsAction = runCatching {
                    node.actionList.any { it.id == actionId }
                }.getOrDefault(true)
                supportsAction && !rect.isEmpty && rect.height() >= minHeight && rect.height() >= rect.width() * 0.6f
            }
            .maxByOrNull { node ->
                val rect = Rect()
                node.getBoundsInScreen(rect)
                rect.width().toLong() * rect.height().toLong()
            }
    }

    private fun collectScrollableNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
    ) {
        if (depth > 22 || out.size >= 40) return
        if (node.isScrollable && node.isVisibleToUser) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectScrollableNodes(child, out, depth + 1)
        }
    }

    suspend fun performSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 260L,
        emitErrorOnFailure: Boolean = true,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val p1 = clampPoint(x1, y1) ?: return false
        val p2 = clampPoint(x2, y2) ?: return false
        val safeDuration = durationMs.coerceIn(80L, 2500L)
        ControlStateHolder.dispatchSwipeVisual(p1.first, p1.second, p2.first, p2.second, safeDuration)
        val path = Path().apply {
            moveTo(p1.first, p1.second)
            lineTo(p2.first, p2.second)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAsync(gesture, commandId)
        if (!ok && emitErrorOnFailure && isCommandActive(commandId)) ControlStateHolder.dispatchErrorVisual()
        return ok
    }

    suspend fun performDrag(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        holdMs: Long = 160L,
        slideMs: Long = 320L,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val p1 = clampPoint(x1, y1) ?: return false
        val p2 = clampPoint(x2, y2) ?: return false
        val total = (holdMs + slideMs).coerceIn(180L, 2500L)
        ControlStateHolder.dispatchSwipeVisual(p1.first, p1.second, p2.first, p2.second, total)
        ControlStateHolder.updateLastAction("Drag (${p1.first.toInt()},${p1.second.toInt()}) -> (${p2.first.toInt()},${p2.second.toInt()})")
        val path = Path().apply {
            moveTo(p1.first, p1.second)
            lineTo(p2.first, p2.second)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, total)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAsync(gesture, commandId)
        if (!ok && isCommandActive(commandId)) ControlStateHolder.dispatchErrorVisual()
        return ok
    }

    suspend fun performPinchZoom(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val (cx, cy) = clampPoint(centerX, centerY) ?: return false
        val (w, _) = screenDimensions()
        val minRadius = w * 0.08f
        val maxRadius = w * 0.34f
        val startOffset = if (zoomIn) minRadius else maxRadius
        val endOffset = if (zoomIn) maxRadius else minRadius

        val seq = ControlStateHolder.dispatchTapVisual(cx, cy, CURSOR_GLIDE_MS)
        ControlStateHolder.awaitCursorArrival(seq, timeoutMs = CURSOR_GLIDE_MS + 180L)
        if (!isCommandActive(commandId)) return false
        ControlStateHolder.updateLastAction(if (zoomIn) "Zoom in" else "Zoom out")

        val pathA = Path().apply {
            moveTo((cx - startOffset).coerceAtLeast(16f), cy)
            lineTo((cx - endOffset).coerceAtLeast(16f), cy)
        }
        val pathB = Path().apply {
            moveTo((cx + startOffset).coerceAtMost(w - 16f), cy)
            lineTo((cx + endOffset).coerceAtMost(w - 16f), cy)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(pathA, 0L, 260L))
            .addStroke(GestureDescription.StrokeDescription(pathB, 0L, 260L))
            .build()
        val ok = dispatchGestureAsync(gesture, commandId)
        if (!ok && isCommandActive(commandId)) ControlStateHolder.dispatchErrorVisual()
        return ok
    }

    fun typeText(text: String, nodeId: String? = null): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findNodeById(nodeId)?.takeIf { it.isEditable }
            ?: findFirstEditable(root)
            ?: findNodeById(nodeId)
            ?: return false

        if (target.isPassword) return false

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            val rect = Rect()
            target.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                ControlStateHolder.dispatchTypingVisual(rect.centerX().toFloat(), rect.centerY().toFloat())
            }
            ControlStateHolder.updateLastAction("Typed ${text.length} chars")
        } else {
            ControlStateHolder.dispatchErrorVisual()
        }
        return ok
    }

    /**
     * Full `type_and_search(node_id, x, y, text, submit=true)` implementation:
     * 1. Move Cursor #12 to (x, y) (or node bounds) and tap to focus; wait 350ms.
     * 2. Find focused editable AccessibilityNodeInfo (never touch password fields!) & inject text via ACTION_SET_TEXT.
     * 3. If submit == true: wait 200ms, trigger ACTION_IME_ENTER (API 30+), else tap Search/Go/Send button or top suggestion.
     */
    suspend fun typeAndSearch(
        nodeId: String?,
        x: Float?,
        y: Float?,
        text: String,
        submit: Boolean = true,
        commandId: String? = null,
    ): Boolean {
        if (!isCommandActive(commandId)) return false
        val nodeById = findNodeById(nodeId)
        val targetCoords = when {
            x != null && y != null && (x > 0f || y > 0f) -> clampPoint(x, y)
            else -> resolveNodeCenter(nodeById)
                ?: rootInActiveWindow?.let { findFirstEditable(it) }?.let { resolveNodeCenter(it) }
        }

        if (targetCoords != null) {
            performTap(targetCoords.first, targetCoords.second, nodeId, commandId)
            delay(FOCUS_WAIT_MS)
            if (!isCommandActive(commandId)) return false
        }

        val root = rootInActiveWindow ?: return false
        val inputNode = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findNodeById(nodeId)?.takeIf { it.isEditable }
            ?: targetCoords?.let { findEditableAt(root, it.first, it.second) }
            ?: findFirstEditable(root)
            ?: findNodeById(nodeId)
            ?: return false

        if (inputNode.isPassword) {
            ControlStateHolder.dispatchErrorVisual()
            return false
        }

        if (!isCommandActive(commandId)) return false
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typedOk = inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!typedOk) {
            ControlStateHolder.dispatchErrorVisual()
            return false
        }

        resolveNodeCenter(inputNode)?.let { (cx, cy) ->
            ControlStateHolder.dispatchTypingVisual(cx, cy)
        }
        ControlStateHolder.updateLastAction("Typed \"$text\"")
        if (!submit) return true

        delay(SUBMIT_WAIT_MS)
        if (!isCommandActive(commandId)) return false

        // Attempt native IME Enter / Search action on API 30+ (exactly once)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val imeSupported = runCatching {
                inputNode.actionList.any {
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                }
            }.getOrDefault(true)
            if (imeSupported) {
                val submitted = inputNode.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                )
                if (submitted) {
                    ControlStateHolder.updateLastAction("Submitted \"$text\"")
                    return true
                }
            }
        }

        // Fallback: Find and tap visible Search / Go / Send button or top search suggestion ONCE
        if (!isCommandActive(commandId)) return false
        val freshRoot = rootInActiveWindow ?: return false
        val inputRect = Rect().also { inputNode.getBoundsInScreen(it) }
        val submitCandidate = findSubmitButtonOrSuggestion(freshRoot, inputRect)
        if (submitCandidate != null) {
            if (clickNodeOrAncestor(submitCandidate)) {
                ControlStateHolder.updateLastAction("Tapped search action")
                return true
            }
            val center = resolveNodeCenter(submitCandidate)
            if (center != null) {
                val tapped = performTap(center.first, center.second, nodeId = null, commandId = commandId)
                if (tapped) ControlStateHolder.updateLastAction("Tapped search action")
                return tapped
            }
        }
        return false
    }

    private fun findSubmitButtonOrSuggestion(
        root: AccessibilityNodeInfo,
        inputRect: Rect,
    ): AccessibilityNodeInfo? {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        collectAllNodes(root, candidates, depth = 0)

        // Priority 1: Explicit Search / Go / Send / Submit button by resourceId or label
        for (node in candidates) {
            if (!node.isVisibleToUser || node.isEditable) continue
            val resId = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
            val label = buildString {
                append(node.text?.toString().orEmpty())
                append(' ')
                append(node.contentDescription?.toString().orEmpty())
            }.lowercase(Locale.ROOT).trim()

            val matchesRes = SUBMIT_RESOURCE_ID_HINTS.any { resId.contains(it) }
            val matchesLabel = SUBMIT_BUTTON_KEYWORDS.any { kw ->
                label == kw || label.startsWith("$kw ") || label.endsWith(" $kw")
            }
            if ((matchesRes || matchesLabel) && node.isClickable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (!r.isEmpty) return node
            }
        }

        // Priority 2: Top search suggestion clickable item positioned just below the input box
        var bestSuggestion: AccessibilityNodeInfo? = null
        var bestTop = Int.MAX_VALUE
        for (node in candidates) {
            if (!node.isVisibleToUser || !node.isClickable || node.isEditable) continue
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty || r.height() < 24) continue
            val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
            if (label.isEmpty()) continue
            if (r.top >= inputRect.bottom - 10 && r.top < inputRect.bottom + 420 && r.top < bestTop) {
                bestTop = r.top
                bestSuggestion = node
            }
        }
        return bestSuggestion
    }

    private fun collectAllNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
    ) {
        if (out.size >= 160 || depth > 24) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectAllNodes(child, out, depth + 1)
        }
    }

    private fun findEditableAt(node: AccessibilityNodeInfo, x: Float, y: Float): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.contains(x.toInt(), y.toInt())) return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableAt(child, x, y)
            if (found != null) return found
        }
        return null
    }

    fun openAppByPackage(packageNameOrName: String): Boolean {
        val launched = InstalledAppsHelper.launchApp(this, packageNameOrName)
        if (launched != null) {
            ControlStateHolder.updateLastAction("Opened ${launched.displayName}")
            return true
        }
        ControlStateHolder.dispatchErrorVisual()
        return false
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditable(child)
            if (found != null) return found
        }
        return null
    }

    fun pressHome(): Boolean {
        ControlStateHolder.updateLastAction("Home")
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    fun pressBack(): Boolean {
        ControlStateHolder.updateLastAction("Back")
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    fun openRecents(): Boolean {
        ControlStateHolder.updateLastAction("Recents")
        return performGlobalAction(GLOBAL_ACTION_RECENTS)
    }

    private suspend fun dispatchGestureAsync(
        gesture: GestureDescription,
        commandId: String? = null,
    ): Boolean = gestureMutex.withLock {
        if (!isCommandActive(commandId)) return@withLock false
        suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(isCommandActive(commandId))
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }
}
