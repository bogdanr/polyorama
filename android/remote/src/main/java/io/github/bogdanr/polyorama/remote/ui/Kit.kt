package io.github.bogdanr.polyorama.remote.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * The phone's component kit (phone UI plan v4): plain framework Views dressed by [T], so the app
 * gets ripples, press motion, haptics, chips, sheets and empty states without any library.
 * Every factory returns a ready View; callers only add layout params.
 */
object K {
    enum class Style { FILLED, TONAL, OUTLINE, TEXT }

    // ---- primitives ----------------------------------------------------------------------------

    fun text(
        ctx: Context, s: CharSequence, size: Float = T.BODY, color: Int = T.TEXT,
        face: android.graphics.Typeface = T.REGULAR, lines: Int = 0,
    ): TextView = TextView(ctx).apply {
        text = s
        textSize = size
        setTextColor(color)
        typeface = face
        includeFontPadding = false
        setLineSpacing(0f, 1.15f)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    fun glyph(ctx: Context, g: Glyph, color: Int, sizeDp: Float = 24f, strokeDp: Float = 2f): GlyphDrawable =
        GlyphDrawable(g, color, T.dp(ctx, sizeDp), T.dpf(ctx, strokeDp))

    fun icon(ctx: Context, g: Glyph, color: Int = T.TEXT, sizeDp: Float = 24f, strokeDp: Float = 2f): ImageView =
        ImageView(ctx).apply {
            setImageDrawable(glyph(ctx, g, color, sizeDp, strokeDp))
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    fun surface(ctx: Context, fill: Int, radiusDp: Float = T.R_MEDIUM, stroke: Int = 0, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = T.dpf(ctx, radiusDp)
            setColor(fill)
            if (stroke != 0) setStroke(T.dp(ctx, strokeDp).coerceAtLeast(1), stroke)
        }

    fun oval(fill: Int): GradientDrawable = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }

    /** Ripple + a small press-in scale: what makes a View feel touchable. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, radiusDp: Float = T.R_MEDIUM, ripple: Int = T.alpha(Color.WHITE, 0.10f), scale: Boolean = true): View {
        val mask: Drawable = if (radiusDp < 0) oval(Color.WHITE) else surface(v.context, Color.WHITE, radiusDp)
        v.foreground = RippleDrawable(ColorStateList.valueOf(ripple), null, mask)
        if (scale && T.animate(v.context)) {
            v.setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.animate().scaleX(1f).scaleY(1f).setDuration(T.FAST).setInterpolator(DecelerateInterpolator()).start()
                }
                false
            }
        }
        return v
    }

    fun haptic(v: View, strong: Boolean = false) {
        v.performHapticFeedback(
            if (strong && android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    fun onTap(v: View, fn: () -> Unit) {
        v.isClickable = true
        v.setOnClickListener { haptic(it); fn() }
    }

    fun spacer(ctx: Context, hDp: Float): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, T.dp(ctx, hDp))
    }

    /**
     * Flexible space in a row. Its height is 1 px on purpose: a plain View answers an AT_MOST
     * measure with the whole height, which blew up rows re-measured at a fixed height.
     */
    fun fill(ctx: Context): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    fun divider(ctx: Context, insetDp: Float = 0f): View = View(ctx).apply {
        setBackgroundColor(T.OUTLINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            marginStart = T.dp(ctx, insetDp)
        }
    }

    fun col(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h).apply { if (weight > 0f) this.weight = weight }

    fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    fun margins(p: LinearLayout.LayoutParams, ctx: Context, l: Float = 0f, t: Float = 0f, r: Float = 0f, b: Float = 0f) =
        p.apply { setMargins(T.dp(ctx, l), T.dp(ctx, t), T.dp(ctx, r), T.dp(ctx, b)) }

    fun padding(v: View, ctx: Context, h: Float, vert: Float = h) =
        v.setPadding(T.dp(ctx, h), T.dp(ctx, vert), T.dp(ctx, h), T.dp(ctx, vert))

    // ---- controls ------------------------------------------------------------------------------

    /** A round 48 dp icon button; [fill] 0 = transparent (just the ripple). */
    fun iconButton(
        ctx: Context, g: Glyph, desc: String, color: Int = T.TEXT, fill: Int = 0,
        sizeDp: Float = 48f, iconDp: Float = 24f, onTap: () -> Unit,
    ): ImageView = ImageView(ctx).apply {
        setImageDrawable(glyph(ctx, g, color, iconDp, if (iconDp >= 28f) 2.4f else 2f))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = desc
        if (fill != 0) background = oval(fill)
        layoutParams = LinearLayout.LayoutParams(T.dp(ctx, sizeDp), T.dp(ctx, sizeDp))
        pressable(this, -1f)
        onTap(this, onTap)
    }

    /** A pill button with an optional leading icon, in one of four emphasis levels. */
    fun button(
        ctx: Context, label: String, g: Glyph? = null, style: Style = Style.TONAL,
        accent: Int = T.PRIMARY, heightDp: Float = 48f, onTap: () -> Unit,
    ): LinearLayout {
        val fg = when (style) {
            Style.FILLED -> Color.BLACK
            Style.TONAL, Style.OUTLINE, Style.TEXT -> if (accent == T.TEXT) T.TEXT else accent
        }
        val b = row(ctx).apply {
            gravity = Gravity.CENTER
            minimumHeight = T.dp(ctx, heightDp)
            setPadding(T.dp(ctx, 18f), 0, T.dp(ctx, 20f), 0)
            background = when (style) {
                Style.FILLED -> surface(ctx, accent, 100f)
                Style.TONAL -> surface(ctx, if (accent == T.TEXT) T.S3 else T.tonal(accent), 100f)
                Style.OUTLINE -> surface(ctx, 0, 100f, T.OUTLINE)
                Style.TEXT -> null
            }
            contentDescription = label
        }
        if (g != null) b.addView(ImageView(ctx).apply { setImageDrawable(glyph(ctx, g, fg, 18f, 2.2f)) },
            margins(wrap(), ctx, r = 8f))
        b.addView(text(ctx, label, T.LABEL + 1f, fg, T.MEDIUM, lines = 1))
        pressable(b, 100f)
        onTap(b, onTap)
        return b
    }

    /** A raised surface with 16 dp padding, the container for every grouped thing. */
    fun card(ctx: Context, fill: Int = T.S1, radiusDp: Float = T.R_MEDIUM, stroke: Int = 0, padDp: Float = 16f): LinearLayout =
        col(ctx).apply {
            background = surface(ctx, fill, radiusDp, stroke)
            padding(this, ctx, padDp)
            clipToOutline = true
        }

    /** A filter chip: outlined at rest, tonal with a check when selected. */
    fun chip(ctx: Context, label: String, selected: Boolean, accent: Int = T.PRIMARY, g: Glyph? = null, onTap: () -> Unit): View {
        val c = row(ctx).apply {
            minimumHeight = T.dp(ctx, 36f)
            setPadding(T.dp(ctx, if (selected || g != null) 10f else 14f), 0, T.dp(ctx, 14f), 0)
            background = if (selected) surface(ctx, T.tonal(accent), 10f, T.alpha(accent, 0.5f))
            else surface(ctx, 0, 10f, T.OUTLINE)
            contentDescription = label
            isSelected = selected
        }
        val ig = if (selected) Glyph.CHECK else g
        if (ig != null) c.addView(ImageView(ctx).apply {
            setImageDrawable(glyph(ctx, ig, if (selected) accent else T.TEXT2, 16f, 2.2f))
        }, margins(wrap(), ctx, r = 6f))
        c.addView(text(ctx, label, T.LABEL, if (selected) accent else T.TEXT2, T.MEDIUM, lines = 1))
        pressable(c, 10f)
        onTap(c, onTap)
        return c
    }

    /** A horizontally scrolling chip strip; add chips to the returned row. */
    fun chipStrip(ctx: Context): Pair<HorizontalScrollView, LinearLayout> {
        val inner = row(ctx)
        val sv = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addView(inner)
        }
        return sv to inner
    }

    fun chipLp(ctx: Context) = margins(wrap(), ctx, r = 8f)

    /** Segmented control: one row of equal options, the selected one filled. */
    fun segmented(ctx: Context, options: List<Pair<String, String>>, selected: String?, accent: Int = T.PRIMARY, onPick: (String) -> Unit): View {
        val r = row(ctx).apply {
            background = surface(ctx, T.S2, 14f)
            setPadding(T.dp(ctx, 3f), T.dp(ctx, 3f), T.dp(ctx, 3f), T.dp(ctx, 3f))
        }
        for ((id, label) in options) {
            val on = id.equals(selected, ignoreCase = true)
            val t = text(ctx, label, T.LABEL, if (on) Color.BLACK else T.TEXT2, T.MEDIUM, lines = 1).apply {
                gravity = Gravity.CENTER
                minHeight = T.dp(ctx, 40f)
                setPadding(T.dp(ctx, 8f), 0, T.dp(ctx, 8f), 0)
                background = if (on) surface(ctx, accent, 11f) else null
                contentDescription = label
                isSelected = on
            }
            pressable(t, 11f, scale = false)
            onTap(t) { if (!on) onPick(id) }
            r.addView(t, lp(w = 0, weight = 1f))
        }
        return r
    }

    /** A header above a group: label, plus an optional action on the right. */
    fun sectionHeader(ctx: Context, title: String, action: String? = null, onAction: (() -> Unit)? = null): View {
        val r = row(ctx).apply { setPadding(T.dp(ctx, 4f), T.dp(ctx, 20f), 0, T.dp(ctx, 10f)) }
        r.addView(text(ctx, title, T.HEADLINE, T.TEXT, T.MEDIUM), lp(w = 0, weight = 1f))
        if (action != null && onAction != null) {
            val a = text(ctx, action, T.LABEL, T.PRIMARY, T.MEDIUM).apply { padding(this, ctx, 8f, 6f) }
            pressable(a, 8f, scale = false)
            onTap(a, onAction)
            r.addView(a)
        }
        return r
    }

    /** A list row: leading icon, title + subtitle, trailing value, chevron. */
    fun listRow(
        ctx: Context, title: CharSequence, sub: CharSequence? = null, g: Glyph? = null,
        trailing: CharSequence? = null, chevron: Boolean = false, accent: Int = T.TEXT2,
        onTap: (() -> Unit)? = null,
    ): LinearLayout {
        val r = row(ctx).apply {
            minimumHeight = T.dp(ctx, 56f)
            setPadding(T.dp(ctx, 16f), T.dp(ctx, 10f), T.dp(ctx, 12f), T.dp(ctx, 10f))
        }
        if (g != null) {
            r.addView(FrameLayout(ctx).apply {
                background = surface(ctx, T.tonal(accent), 12f)
                addView(icon(ctx, g, accent, 20f, 2f), FrameLayout.LayoutParams(T.dp(ctx, 36f), T.dp(ctx, 36f)))
            }, margins(LinearLayout.LayoutParams(T.dp(ctx, 36f), T.dp(ctx, 36f)), ctx, r = 14f))
        }
        val c = col(ctx)
        c.addView(text(ctx, title, T.BODY, T.TEXT, T.REGULAR, lines = 2))
        if (!sub.isNullOrEmpty()) c.addView(text(ctx, sub, T.CAPTION + 1f, T.TEXT2, lines = 2), margins(lp(), ctx, t = 3f))
        r.addView(c, lp(w = 0, weight = 1f))
        if (!trailing.isNullOrEmpty()) r.addView(text(ctx, trailing, T.LABEL + 1f, T.TEXT2, lines = 1).apply {
            maxWidth = T.dp(ctx, 150f)
        }, margins(wrap(), ctx, l = 8f))
        if (chevron) r.addView(icon(ctx, Glyph.CHEVRON_RIGHT, T.TEXT3, 18f, 2.2f), margins(wrap(), ctx, l = 4f))
        if (onTap != null) {
            pressable(r, 0f, scale = false)
            onTap(r, onTap)
        }
        return r
    }

    /** A rounded group of rows with hairline dividers between them (the Settings look). */
    fun group(ctx: Context, rows: List<View>): LinearLayout {
        val g = col(ctx).apply {
            background = surface(ctx, T.S1, T.R_MEDIUM)
            clipToOutline = true
        }
        rows.forEachIndexed { i, v ->
            if (i > 0) g.addView(divider(ctx, 16f))
            g.addView(v)
        }
        return g
    }

    fun switch(ctx: Context, checked: Boolean, accent: Int = T.PRIMARY, onToggle: (Boolean) -> Unit): Switch =
        Switch(ctx).apply {
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(accent, T.TEXT2))
            trackTintList = ColorStateList(states, intArrayOf(T.alpha(accent, 0.45f), T.S3))
            setOnCheckedChangeListener { v, b -> haptic(v); onToggle(b) }
        }

    fun seekBar(ctx: Context, accent: Int = T.PRIMARY): SeekBar = SeekBar(ctx).apply {
        progressTintList = ColorStateList.valueOf(accent)
        thumbTintList = ColorStateList.valueOf(accent)
        progressBackgroundTintList = ColorStateList.valueOf(T.S3)
    }

    fun field(ctx: Context, hint: String, value: String = "", numeric: Boolean = false): EditText = EditText(ctx).apply {
        setText(value)
        this.hint = hint
        textSize = T.BODY
        setTextColor(T.TEXT)
        setHintTextColor(T.TEXT3)
        typeface = T.REGULAR
        isSingleLine = true
        inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
        background = surface(ctx, T.S2, 14f)
        setPadding(T.dp(ctx, 14f), T.dp(ctx, 12f), T.dp(ctx, 14f), T.dp(ctx, 12f))
    }

    /** A pill search field with a leading magnifier and a clear button. */
    fun searchField(ctx: Context, hint: String, onChange: (String) -> Unit): Pair<View, EditText> {
        val box = row(ctx).apply {
            background = surface(ctx, T.S2, 100f)
            minimumHeight = T.dp(ctx, 48f)
            setPadding(T.dp(ctx, 14f), 0, T.dp(ctx, 4f), 0)
        }
        val et = EditText(ctx).apply {
            this.hint = hint
            textSize = T.BODY
            setTextColor(T.TEXT)
            setHintTextColor(T.TEXT3)
            isSingleLine = true
            background = null
            setPadding(T.dp(ctx, 10f), 0, 0, 0)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        val clear = iconButton(ctx, Glyph.CLOSE, "Clear", T.TEXT2, sizeDp = 40f, iconDp = 16f) { et.setText("") }
        clear.visibility = View.GONE
        et.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                clear.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
                onChange(s.toString().trim())
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        box.addView(icon(ctx, Glyph.SEARCH, T.TEXT2, 20f, 2.2f))
        box.addView(et, lp(w = 0, h = T.dp(ctx, 48f), weight = 1f))
        box.addView(clear)
        return box to et
    }

    /** Icon + title + one line + an optional action: what a screen shows when it has nothing. */
    fun emptyState(ctx: Context, g: Glyph, title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null): View {
        val c = col(ctx).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(T.dp(ctx, 24f), T.dp(ctx, 40f), T.dp(ctx, 24f), T.dp(ctx, 40f))
        }
        c.addView(FrameLayout(ctx).apply {
            background = oval(T.S2)
            addView(icon(ctx, g, T.TEXT2, 32f, 2.2f), FrameLayout.LayoutParams(T.dp(ctx, 72f), T.dp(ctx, 72f)))
        }, LinearLayout.LayoutParams(T.dp(ctx, 72f), T.dp(ctx, 72f)))
        c.addView(text(ctx, title, T.HEADLINE, T.TEXT, T.MEDIUM).apply { gravity = Gravity.CENTER }, margins(wrap(), ctx, t = 16f))
        c.addView(text(ctx, body, T.BODY - 1f, T.TEXT2).apply { gravity = Gravity.CENTER }, margins(wrap(), ctx, t = 6f))
        if (action != null && onAction != null) c.addView(button(ctx, action, style = Style.TONAL, onTap = onAction), margins(wrap(), ctx, t = 20f))
        return c
    }

    /** A pulsing placeholder block shown while the first answer is on its way. */
    fun skeleton(ctx: Context, hDp: Float, radiusDp: Float = T.R_MEDIUM): View = View(ctx).apply {
        background = surface(ctx, T.S1, radiusDp)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, T.dp(ctx, hDp))
        if (T.animate(ctx)) {
            alpha = 0.5f
            val a = android.animation.ObjectAnimator.ofFloat(this, View.ALPHA, 0.5f, 1f).apply {
                duration = 700
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = a.start()
                override fun onViewDetachedFromWindow(v: View) = a.cancel()
            })
        }
    }

    /** A small coloured dot (status). */
    fun dot(ctx: Context, color: Int, sizeDp: Float = 8f): View = View(ctx).apply {
        background = oval(color)
        layoutParams = LinearLayout.LayoutParams(T.dp(ctx, sizeDp), T.dp(ctx, sizeDp))
    }
}
