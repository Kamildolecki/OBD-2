package com.insignia.diag

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

class DiagLauncherTilesHelper(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val prefsOrderKey: String,
    private val prefsHiddenKey: String,
    private val tileResNames: List<String>,
    private val isDarkTheme: () -> Boolean,
    private val onLayoutUpdated: (() -> Unit)? = null,
    private val onLog: ((String) -> Unit)? = null
) {

    private data class SlotInfo(
        val parent: ViewGroup,
        val index: Int,
        val lp: ViewGroup.LayoutParams
    )

    private var editMode = false
    private val viewsByName = linkedMapOf<String, View>()
    private val minusBadges = mutableMapOf<String, TextView>()
    private val wiggles = mutableMapOf<String, ObjectAnimator>()
    private val hiddenNames = linkedSetOf<String>()

    private var rootHost: ViewGroup? = null
    private var toolbarView: LinearLayout? = null
    private var toolbarStatusTv: TextView? = null
    private var btnRestoreHidden: Button? = null
    private var btnDoneEdit: Button? = null

    private var draggingName: String? = null
    private var draggingView: View? = null
    private var dragOriginRawX = 0f
    private var dragOriginRawY = 0f
    private var lastSwapTimeMs = 0L
    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null

    fun isEditMode(): Boolean = editMode

    fun attach(
        hostContainer: ViewGroup,
        insertToolbarBefore: View?,
        resolveView: (String) -> View?
    ) {
        detachPreDrawListener()
        rootHost = hostContainer
        viewsByName.clear()
        hiddenNames.clear()

        val savedHidden = prefs.getString(prefsHiddenKey, "")
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it in tileResNames }
            .orEmpty()
        hiddenNames.addAll(savedHidden)

        tileResNames.forEach { name ->
            resolveView(name)?.let { view ->
                viewsByName[name] = view
                disableConflictingLongClick(view)
                setupTileGestures(name, view)
            }
        }

        ensureToolbar(hostContainer, insertToolbarBefore)
        applySavedOrder()
        applyHiddenVisibility()
        installPreDrawListener(hostContainer)
        refreshTheme()
    }

    private fun installPreDrawListener(host: ViewGroup) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (editMode) {
                syncMinusBadgePositions()
            }
            true
        }
        preDrawListener = listener
        host.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun detachPreDrawListener() {
        val host = rootHost ?: return
        val listener = preDrawListener ?: return
        if (host.viewTreeObserver.isAlive) {
            host.viewTreeObserver.removeOnPreDrawListener(listener)
        }
        preDrawListener = null
    }

    private fun disableConflictingLongClick(view: View) {
        view.setOnLongClickListener { true }
        view.isLongClickable = false
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                disableConflictingLongClick(view.getChildAt(i))
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTileGestures(name: String, view: View) {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val longPressMs = 440L

        var downRawX = 0f
        var downRawY = 0f
        var movedTooFar = false
        var enteredEditOnHold = false

        val holdRunnable = Runnable {
            if (!movedTooFar && name !in hiddenNames && view.visibility == View.VISIBLE) {
                enteredEditOnHold = true
                runCatching {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                if (!editMode) {
                    setEditMode(true)
                }
                beginDrag(name, view, downRawX, downRawY)
            }
        }

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    movedTooFar = false
                    enteredEditOnHold = false

                    if (editMode) {
                        beginDrag(name, view, event.rawX, event.rawY)
                        disallowParentScroll(v, true)
                        true
                    } else {
                        v.removeCallbacks(holdRunnable)
                        v.postDelayed(holdRunnable, longPressMs)
                        false
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    if (draggingView === v) {
                        disallowParentScroll(v, true)
                        moveDrag(event.rawX, event.rawY)
                        true
                    } else {
                        if (hypot(event.rawX - downRawX, event.rawY - downRawY) > touchSlop) {
                            movedTooFar = true
                            v.removeCallbacks(holdRunnable)
                        }
                        false
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(holdRunnable)
                    disallowParentScroll(v, false)
                    if (draggingView === v) {
                        endDrag()
                        true
                    } else {
                        enteredEditOnHold
                    }
                }

                else -> false
            }
        }
    }

    private fun disallowParentScroll(view: View, disallow: Boolean) {
        var parent = view.parent
        while (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow)
            parent = parent.parent
        }
    }

    private fun beginDrag(name: String, view: View, rawX: Float, rawY: Float) {
        if (name in hiddenNames || view.visibility != View.VISIBLE) return
        draggingName = name
        draggingView = view
        dragOriginRawX = rawX - view.translationX
        dragOriginRawY = rawY - view.translationY

        wiggles[name]?.cancel()
        view.rotation = 0f
        view.elevation = 28f
        (view.parent as? ViewGroup)?.bringToFront()
        view.bringToFront()
        minusBadges[name]?.bringToFront()

        view.animate()
            .scaleX(1.05f)
            .scaleY(1.05f)
            .alpha(0.96f)
            .setDuration(100L)
            .start()

        syncMinusBadgePositions()
        toolbarStatusTv?.text = "Przeciągnij kafelek i puść, aby ułożyć"
    }

    private fun moveDrag(rawX: Float, rawY: Float) {
        val view = draggingView ?: return
        val name = draggingName ?: return

        view.translationX = rawX - dragOriginRawX
        view.translationY = rawY - dragOriginRawY
        syncMinusBadgePositions()

        val now = System.currentTimeMillis()
        if (now - lastSwapTimeMs < 115L) return

        val targetName = hitTestOtherTile(name, rawX.toInt(), rawY.toInt()) ?: return
        lastSwapTimeMs = now
        swapIntoPosition(name, targetName)
    }

    private fun hitTestOtherTile(excludeName: String, rawX: Int, rawY: Int): String? {
        val rect = Rect()
        for ((name, view) in viewsByName) {
            if (name == excludeName || name in hiddenNames) continue
            if (!view.isShown || view.visibility != View.VISIBLE) continue
            if (!view.getGlobalVisibleRect(rect)) continue
            val insetX = (rect.width() * 0.14f).toInt()
            val insetY = (rect.height() * 0.14f).toInt()
            rect.inset(insetX, insetY)
            if (rect.contains(rawX, rawY)) {
                return name
            }
        }
        return null
    }

    private fun collectVisibleTileSlots(): List<Pair<String, SlotInfo>> {
        val host = rootHost ?: return emptyList()
        val found = mutableListOf<Pair<String, SlotInfo>>()

        fun scanGroup(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                val matched = viewsByName.entries.firstOrNull { it.value === child }?.key
                if (matched != null && matched !in hiddenNames) {
                    found.add(matched to SlotInfo(group, i, child.layoutParams))
                } else if (child is ViewGroup && child !is FrameLayout) {
                    scanGroup(child)
                }
            }
        }

        scanGroup(host)
        return found
    }

    private fun swapIntoPosition(dragName: String, targetName: String) {
        val slotsList = collectVisibleTileSlots()
        val names = slotsList.map { it.first }.toMutableList()
        val slots = slotsList.map { it.second }

        val fromIdx = names.indexOf(dragName)
        val toIdx = names.indexOf(targetName)
        if (fromIdx < 0 || toIdx < 0 || fromIdx == toIdx) return

        val draggedView = viewsByName[dragName] ?: return
        val beforeDragScreen = IntArray(2).also { draggedView.getLocationOnScreen(it) }

        val beforeOthersScreen = mutableMapOf<String, IntArray>()
        names.forEach { n ->
            if (n != dragName) {
                viewsByName[n]?.let { v ->
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    beforeOthersScreen[n] = loc
                }
            }
        }

        names.removeAt(fromIdx)
        names.add(toIdx, dragName)

        names.forEach { n ->
            val v = viewsByName[n] ?: return@forEach
            (v.parent as? ViewGroup)?.removeView(v)
        }
        slots.forEachIndexed { idx, slot ->
            val v = viewsByName[names[idx]] ?: return@forEachIndexed
            val safeIdx = slot.index.coerceIn(0, slot.parent.childCount)
            slot.parent.addView(v, safeIdx, slot.lp)
        }

        saveOrderList(names)

        draggedView.post {
            val afterDragScreen = IntArray(2).also { draggedView.getLocationOnScreen(it) }
            val dX = (beforeDragScreen[0] - afterDragScreen[0]).toFloat()
            val dY = (beforeDragScreen[1] - afterDragScreen[1]).toFloat()
            draggedView.translationX += dX
            draggedView.translationY += dY
            dragOriginRawX -= dX
            dragOriginRawY -= dY
            (draggedView.parent as? ViewGroup)?.bringToFront()
            draggedView.bringToFront()
            minusBadges[dragName]?.bringToFront()

            beforeOthersScreen.forEach { (otherName, prevLoc) ->
                val otherView = viewsByName[otherName] ?: return@forEach
                val curLoc = IntArray(2).also { otherView.getLocationOnScreen(it) }
                val shiftX = (prevLoc[0] - curLoc[0]).toFloat()
                val shiftY = (prevLoc[1] - curLoc[1]).toFloat()
                if (shiftX != 0f || shiftY != 0f) {
                    otherView.translationX += shiftX
                    otherView.translationY += shiftY
                    otherView.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(170L)
                        .withEndAction { syncMinusBadgePositions() }
                        .start()
                }
            }
            syncMinusBadgePositions()
        }
    }

    private fun endDrag() {
        val view = draggingView
        val name = draggingName
        draggingView = null
        draggingName = null

        if (view != null) {
            val startTx = view.translationX
            val startTy = view.translationY
            val startScaleX = view.scaleX
            val startScaleY = view.scaleY
            val startAlpha = view.alpha

            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 185L
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    view.translationX = startTx * (1f - f)
                    view.translationY = startTy * (1f - f)
                    view.scaleX = startScaleX + (1f - startScaleX) * f
                    view.scaleY = startScaleY + (1f - startScaleY) * f
                    view.alpha = startAlpha + (1f - startAlpha) * f
                    syncMinusBadgePositions()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.translationX = 0f
                        view.translationY = 0f
                        view.scaleX = 1f
                        view.scaleY = 1f
                        view.alpha = 1f
                        view.elevation = 0f
                        syncMinusBadgePositions()
                        if (editMode && name != null && name !in hiddenNames && view.visibility == View.VISIBLE) {
                            startJiggleForTile(name, view, 0)
                        }
                    }
                })
                start()
            }
        }

        if (editMode) {
            toolbarStatusTv?.text = "Tryb edycji · − ukrywa · przeciągnij, aby zmienić"
        }
        onLayoutUpdated?.invoke()
    }

    fun setEditMode(enabled: Boolean) {
        editMode = enabled
        toolbarView?.visibility = if (enabled) View.VISIBLE else View.GONE

        if (enabled) {
            toolbarStatusTv?.text = "Tryb edycji · − ukrywa · przeciągnij, aby zmienić"
            createOrShowMinusBadges()
            startAllJiggles()
            onLog?.invoke("Tryb edycji kafelków włączony.")
        } else {
            draggingView = null
            draggingName = null
            stopAllJiggles()
            hideAllMinusBadges()
            onLayoutUpdated?.invoke()
            onLog?.invoke("Zapisano układ kafelków.")
        }
    }

    fun shouldConsumeClick(resName: String): Boolean = editMode

    private fun createOrShowMinusBadges() {
        val host = rootHost ?: return
        val density = context.resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt().coerceAtLeast(1)

        viewsByName.forEach { (name, tile) ->
            if (name in hiddenNames || !tile.isShown || tile.visibility != View.VISIBLE) {
                minusBadges[name]?.visibility = View.GONE
                return@forEach
            }

            val badge = minusBadges[name] ?: TextView(context).apply {
                text = "−"
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                elevation = 36f
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#DC2626"))
                    setStroke(dp(1.5f), Color.WHITE)
                }
                val size = dp(24f)
                layoutParams = ViewGroup.LayoutParams(size, size)
                setOnClickListener {
                    if (editMode && draggingView == null) {
                        hideTile(name)
                    }
                }
                host.addView(this)
                minusBadges[name] = this
            }
            badge.visibility = View.VISIBLE
            badge.bringToFront()
        }

        host.post { syncMinusBadgePositions() }
    }

    private fun hideAllMinusBadges() {
        minusBadges.values.forEach { it.visibility = View.GONE }
    }

    private fun syncMinusBadgePositions() {
        val host = rootHost ?: return
        if (!editMode) {
            hideAllMinusBadges()
            return
        }
        val hostLoc = IntArray(2).also { host.getLocationOnScreen(it) }
        val density = context.resources.displayMetrics.density
        val sizePx = (24f * density).toInt()
        val insetPx = (5f * density).toInt()

        viewsByName.forEach { (name, tile) ->
            val badge = minusBadges[name] ?: return@forEach
            if (name in hiddenNames || !tile.isShown || tile.visibility != View.VISIBLE || tile.width <= 0 || tile.height <= 0) {
                badge.visibility = View.GONE
                return@forEach
            }
            val tileLoc = IntArray(2).also { tile.getLocationOnScreen(it) }
            val tileW = (tile.width * tile.scaleX).toInt()
            val targetX = (tileLoc[0] - hostLoc[0] + tileW - sizePx - insetPx).toFloat()
            val targetY = (tileLoc[1] - hostLoc[1] + insetPx).toFloat()
            badge.x = targetX
            badge.y = targetY
            badge.visibility = View.VISIBLE
            badge.bringToFront()
        }
    }

    private fun hideTile(name: String) {
        val view = viewsByName[name] ?: return
        wiggles[name]?.cancel()
        view.rotation = 0f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.visibility = View.GONE
        minusBadges[name]?.visibility = View.GONE

        hiddenNames.add(name)
        prefs.edit().putString(prefsHiddenKey, hiddenNames.joinToString(",")).apply()
        updateRestoreButtonState()

        onLayoutUpdated?.invoke()
        rootHost?.post { syncMinusBadgePositions() }
        onLog?.invoke("Ukryto kafelek.")
    }

    private fun restoreAllTiles() {
        hiddenNames.clear()
        prefs.edit().remove(prefsHiddenKey).remove(prefsOrderKey).apply()

        viewsByName.forEach { (_, v) ->
            v.visibility = View.VISIBLE
            v.translationX = 0f
            v.translationY = 0f
            v.scaleX = 1f
            v.scaleY = 1f
            v.rotation = 0f
        }

        val slotsList = collectVisibleTileSlots()
        val defaultNames = tileResNames.filter { it in viewsByName && it !in hiddenNames }
        if (slotsList.size == defaultNames.size && defaultNames.size >= 2) {
            val slots = slotsList.map { it.second }
            defaultNames.forEach { n ->
                val v = viewsByName[n] ?: return@forEach
                (v.parent as? ViewGroup)?.removeView(v)
            }
            slots.forEachIndexed { idx, slot ->
                val v = viewsByName[defaultNames[idx]] ?: return@forEachIndexed
                val safeIdx = slot.index.coerceIn(0, slot.parent.childCount)
                slot.parent.addView(v, safeIdx, slot.lp)
            }
        }

        updateRestoreButtonState()
        onLayoutUpdated?.invoke()
        if (editMode) {
            createOrShowMinusBadges()
            startAllJiggles()
        }
        onLog?.invoke("Przywrócono wszystkie kafelki.")
    }

    private fun applyHiddenVisibility() {
        viewsByName.forEach { (name, view) ->
            view.visibility = if (name in hiddenNames) View.GONE else View.VISIBLE
        }
        updateRestoreButtonState()
    }

    private fun updateRestoreButtonState() {
        val hasHiddenOrCustom = hiddenNames.isNotEmpty() || !prefs.getString(prefsOrderKey, null).isNullOrBlank()
        btnRestoreHidden?.isEnabled = hasHiddenOrCustom
        btnRestoreHidden?.alpha = if (hasHiddenOrCustom) 1f else 0.55f
    }

    private fun startJiggleForTile(name: String, view: View, index: Int) {
        wiggles[name]?.cancel()
        val dir = if (index % 2 == 0) 1f else -1f
        wiggles[name] = ObjectAnimator.ofFloat(view, View.ROTATION, -2.2f * dir, 2.2f * dir).apply {
            duration = 145L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            startDelay = (index * 20L).coerceAtMost(120L)
            start()
        }
    }

    private fun startAllJiggles() {
        stopAllJiggles()
        viewsByName.entries.forEachIndexed { idx, (name, view) ->
            if (name !in hiddenNames && name != draggingName && view.visibility == View.VISIBLE) {
                startJiggleForTile(name, view, idx)
            }
        }
    }

    private fun stopAllJiggles() {
        wiggles.values.forEach { it.cancel() }
        wiggles.clear()
        viewsByName.values.forEach { view ->
            view.animate().cancel()
            view.rotation = 0f
            view.translationX = 0f
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            view.alpha = 1f
            view.elevation = 0f
        }
    }

    private fun saveOrderList(names: List<String>) {
        prefs.edit().putString(prefsOrderKey, names.joinToString(",")).apply()
        updateRestoreButtonState()
    }

    private fun applySavedOrder() {
        val saved = prefs.getString(prefsOrderKey, null)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it in viewsByName }
            .orEmpty()
        if (saved.size < 2) return

        val visibleSlots = collectVisibleTileSlots()
        val filteredSaved = saved.filter { it !in hiddenNames }
        if (visibleSlots.size != filteredSaved.size) return

        val slots = visibleSlots.map { it.second }
        filteredSaved.forEach { n ->
            val v = viewsByName[n] ?: return@forEach
            (v.parent as? ViewGroup)?.removeView(v)
        }
        slots.forEachIndexed { idx, slot ->
            val v = viewsByName[filteredSaved[idx]] ?: return@forEachIndexed
            val safeIdx = slot.index.coerceIn(0, slot.parent.childCount)
            slot.parent.addView(v, safeIdx, slot.lp)
        }
    }

    private fun ensureToolbar(host: ViewGroup, insertBefore: View?) {
        if (toolbarView != null) return
        val density = context.resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt().coerceAtLeast(1)

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10f)
            }
        }

        val tv = TextView(context).apply {
            text = "Tryb edycji · − ukrywa · przeciągnij, aby zmienić"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
        }

        val btnRestore = Button(context).apply {
            text = "Przywróć"
            textSize = 12f
            isAllCaps = false
            backgroundTintList = null
            setOnClickListener { restoreAllTiles() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36f)
            ).apply {
                marginEnd = dp(6f)
            }
        }

        val btnDone = Button(context).apply {
            text = "Gotowe"
            textSize = 12f
            isAllCaps = false
            backgroundTintList = null
            setOnClickListener { setEditMode(false) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36f)
            )
        }

        bar.addView(tv)
        bar.addView(btnRestore)
        bar.addView(btnDone)

        val idx = if (insertBefore != null) host.indexOfChild(insertBefore) else -1
        if (idx >= 0) {
            host.addView(bar, idx)
        } else {
            host.addView(bar, 0)
        }

        toolbarView = bar
        toolbarStatusTv = tv
        btnRestoreHidden = btnRestore
        btnDoneEdit = btnDone
        updateRestoreButtonState()
    }

    fun refreshTheme() {
        val bar = toolbarView ?: return
        val restoreBtn = btnRestoreHidden ?: return
        val doneBtn = btnDoneEdit ?: return
        val dark = isDarkTheme()
        val density = context.resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt().coerceAtLeast(1)

        bar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12f).toFloat()
            setColor(Color.parseColor(if (dark) "#1E293B" else "#DBEAFE"))
            setStroke(dp(1.5f), Color.parseColor(if (dark) "#38BDF8" else "#2563EB"))
        }
        toolbarStatusTv?.setTextColor(Color.parseColor(if (dark) "#F8FAFC" else "#0F172A"))

        restoreBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8f).toFloat()
            setColor(Color.parseColor(if (dark) "#0F172A" else "#FFFFFF"))
            setStroke(dp(1f), Color.parseColor(if (dark) "#64748B" else "#94A3B8"))
        }
        restoreBtn.setTextColor(Color.parseColor(if (dark) "#E2E8F0" else "#334155"))

        doneBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8f).toFloat()
            setColor(Color.parseColor("#2563EB"))
            setStroke(dp(1f), Color.parseColor("#1D4ED8"))
        }
        doneBtn.setTextColor(Color.WHITE)

        if (editMode) {
            rootHost?.post { syncMinusBadgePositions() }
        }
    }
}
