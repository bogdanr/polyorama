package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The walls' design tokens, as plain Android views (plan S2.1/S3.4). Same black surface, same
 * neutrals and the same accent per projector number as `Design.kt`, so the phone and the walls
 * look like one product without a Compose dependency.
 */
object Ui {
    val TEXT = Color.rgb(0xD9, 0xD9, 0xD9)
    val DIM = Color.rgb(0x6E, 0x6E, 0x6E)
    val FAINT = Color.rgb(0x2E, 0x2E, 0x2E)
    val LINE = Color.rgb(0x1E, 0x1E, 0x1E)
    val ALERT = Color.rgb(0xFF, 0x5A, 0x4A)
    val BLACK = Color.BLACK

    private val ACCENTS = intArrayOf(
        Color.rgb(0x3F, 0xD8, 0xE8), Color.rgb(0xFF, 0xB5, 0x4A), Color.rgb(0xFF, 0x5C, 0xA8),
        Color.rgb(0xA6, 0xE8, 0x6B), Color.rgb(0xA8, 0x8B, 0xFF), Color.rgb(0x5A, 0x9B, 0xFF),
    )

    fun accent(wall: Int): Int = ACCENTS[Math.floorMod(wall, ACCENTS.size)]

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun round(fill: Int, stroke: Int = 0, radius: Float = 16f, ctx: Context? = null): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = ctx?.let { dp(it, radius).toFloat() } ?: radius
        d.setColor(fill)
        if (stroke != 0) d.setStroke(ctx?.let { dp(it, 1f) } ?: 1, stroke)
        return d
    }

    fun text(ctx: Context, s: CharSequence, size: Float = 15f, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    fun button(ctx: Context, label: CharSequence, accent: Int = 0, onTap: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setTextColor(if (accent != 0) accent else TEXT)
            background = round(Color.rgb(0x07, 0x07, 0x07), if (accent != 0) accent else LINE, 14f, ctx)
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(ctx, 14f), dp(ctx, 10f), dp(ctx, 14f), dp(ctx, 10f))
            setOnClickListener { onTap() }
        }

    fun card(ctx: Context, accent: Int = 0): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.rgb(0x07, 0x07, 0x07), if (accent != 0) accent else LINE, 18f, ctx)
            setPadding(dp(ctx, 14f), dp(ctx, 12f), dp(ctx, 14f), dp(ctx, 12f))
        }

    fun row(ctx: Context, gap: Float = 8f): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (gap > 0) setPadding(0, 0, 0, 0)
        }

    fun col(ctx: Context): LinearLayout =
        LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun spacer(ctx: Context, h: Float): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(0, dp(ctx, h))
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h).apply { if (weight > 0f) this.weight = weight }

    fun frame(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.MATCH_PARENT): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(w, h)

    // ---- The settings IA kit (settings-ia plan v1, P2) ----------------------------------------
    // One component per row kind, so a value row and an action row never look alike: value rows
    // carry a control, action rows carry a chevron, link rows show the destination's live state.

    /** A list row: title, optional subtitle, optional trailing text, chevron for action rows. */
    fun listRow(
        ctx: Context, title: CharSequence, sub: CharSequence? = null,
        trailing: CharSequence? = null, chevron: Boolean = false, accent: Int = 0,
        onTap: (() -> Unit)? = null,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 4f), dp(ctx, 14f), dp(ctx, 4f), dp(ctx, 14f))
            minimumHeight = dp(ctx, 48f)
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(ctx, title, 16f, TEXT))
        if (sub != null) col.addView(text(ctx, sub, 12f, DIM))
        row.addView(col, lp(w = 0, weight = 1f))
        if (trailing != null) row.addView(text(ctx, trailing, 14f, if (accent != 0) accent else DIM))
        if (chevron) row.addView(text(ctx, "  ›", 18f, DIM))
        if (onTap != null) row.setOnClickListener { onTap() }
        return row
    }

    /** A switch row: the whole row toggles, and the switch shows the current value. */
    fun switchRow(
        ctx: Context, title: CharSequence, sub: CharSequence? = null,
        checked: Boolean, onToggle: (Boolean) -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 4f), dp(ctx, 12f), dp(ctx, 4f), dp(ctx, 12f))
            minimumHeight = dp(ctx, 48f)
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(ctx, title, 16f, TEXT))
        if (sub != null) col.addView(text(ctx, sub, 12f, DIM))
        row.addView(col, lp(w = 0, weight = 1f))
        val sw = android.widget.Switch(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onToggle(v) }
        }
        row.addView(sw)
        row.setOnClickListener { sw.isChecked = !sw.isChecked }
        return row
    }

    /** Segmented control for an enum of at most four options; the rest open a sheet. */
    fun segmented(ctx: Context, options: List<String>, selected: String?, onPick: (String) -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(Color.rgb(0x07, 0x07, 0x07), LINE, 14f, ctx)
            setPadding(dp(ctx, 3f), dp(ctx, 3f), dp(ctx, 3f), dp(ctx, 3f))
        }
        for (o in options) {
            val on = o.equals(selected, ignoreCase = true)
            val b = text(ctx, o.replace('_', ' '), 14f, if (on) BLACK else DIM, bold = on).apply {
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 10f), dp(ctx, 9f), dp(ctx, 10f), dp(ctx, 9f))
                background = if (on) round(accent(0), 0, 11f, ctx) else null
                setOnClickListener { onPick(o) }
            }
            row.addView(b, lp(w = 0, weight = 1f))
        }
        return row
    }

    /** Slider plus a numeric field: a wide range is easier to hit exactly by typing. */
    fun sliderRow(
        ctx: Context, value: Int, min: Int, max: Int,
        onSet: (Int) -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val s = android.widget.SeekBar(ctx).apply {
            this.max = max - min
            progress = (value - min).coerceIn(0, max - min)
        }
        val field = android.widget.EditText(ctx).apply {
            setText(value.toString())
            textSize = 15f
            setTextColor(TEXT)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            background = round(Color.rgb(0x07, 0x07, 0x07), LINE, 10f, ctx)
            setPadding(dp(ctx, 6f), dp(ctx, 4f), dp(ctx, 6f), dp(ctx, 4f))
        }
        var last = value
        s.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val v = min + p
                if (v != last) { last = v; field.setText(v.toString()); onSet(v) }
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })
        field.setOnEditorActionListener { _, _, _ ->
            val v = field.text.toString().toIntOrNull()?.coerceIn(min, max) ?: return@setOnEditorActionListener false
            if (v != last) { last = v; s.progress = v - min; onSet(v) }
            false
        }
        row.addView(s, lp(w = 0, weight = 1f))
        row.addView(field, LinearLayout.LayoutParams(dp(ctx, 64f), dp(ctx, 40f)).apply { setMargins(dp(ctx, 10f), 0, 0, 0) })
        return row
    }

    /** A searchable bottom sheet for long enums (time zones, interactive modes). */
    fun sheet(ctx: Context, title: String, options: List<String>, onPick: (String) -> Unit) {
        val d = android.app.Dialog(ctx, android.R.style.Theme_Material_Dialog_NoActionBar)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0x0B, 0x0B, 0x0B))
            setPadding(dp(ctx, 16f), dp(ctx, 14f), dp(ctx, 16f), dp(ctx, 14f))
        }
        root.addView(text(ctx, title, 18f, TEXT, bold = true))
        val search = android.widget.EditText(ctx).apply {
            hint = "Search"
            textSize = 15f
            setTextColor(TEXT)
            setHintTextColor(DIM)
            background = round(Color.rgb(0x07, 0x07, 0x07), LINE, 12f, ctx)
            setPadding(dp(ctx, 12f), dp(ctx, 8f), dp(ctx, 12f), dp(ctx, 8f))
        }
        root.addView(search, lp(h = dp(ctx, 44f)).apply { setMargins(0, dp(ctx, 10f), 0, dp(ctx, 6f)) })
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroller = android.widget.ScrollView(ctx).apply { addView(list) }
        root.addView(scroller, lp(h = 0, weight = 1f))
        fun fill(q: String) {
            list.removeAllViews()
            for (o in options.filter { q.isEmpty() || it.contains(q, ignoreCase = true) }.take(200)) {
                list.addView(listRow(ctx, o, onTap = { d.dismiss(); onPick(o) }))
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = fill(s.toString())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        fill("")
        d.setContentView(root)
        d.show()
    }

    /** A section header inside a settings screen. */
    fun section(ctx: Context, title: CharSequence): View =
        text(ctx, title.toString().uppercase(), 11f, DIM, bold = true).apply {
            setPadding(dp(ctx, 4f), dp(ctx, 18f), dp(ctx, 4f), dp(ctx, 6f))
        }

    /** The scope badge every row carries permanently: `All walls`, `Wall 2`, `Wall 2 override`. */
    fun scopeBadge(ctx: Context, scope: String, wall: Int?): View {
        val label = when (scope) {
            "cluster" -> "All walls"
            "override" -> "Wall ${(wall ?: 0) + 1} override"
            else -> "Wall ${(wall ?: 0) + 1}"
        }
        return text(ctx, label, 11f, if (scope == "cluster") DIM else accent(wall ?: 0)).apply {
            setPadding(dp(ctx, 4f), 0, dp(ctx, 4f), 0)
        }
    }
}
