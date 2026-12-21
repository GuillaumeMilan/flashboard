package fr.pwall

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ClipDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Ce que les feuilles lisent et modifient du bloc ; l'activité en est le propriétaire. */
interface StickerHost {
    val meta: BlocMeta
    fun isPlaced(kind: StickerKind): Boolean
    fun setMeta(meta: BlocMeta)
    /** Pose l'autocollant à sa place par défaut (sans effet s'il y est déjà). */
    fun place(kind: StickerKind)
    fun unplace(kind: StickerKind)
}

/** Les feuilles du bas : le plateau d'autocollants, puis la saisie du nom, de la cotation et du texte libre. */
class StickerSheets(private val ctx: Context, private val host: StickerHost) {
    private var dialog: Dialog? = null
    private val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private var lastSystem = GradeSystem.COLOR

    fun tray() = show(trayView())

    fun name() = show(textView("Nom du bloc", "Nom du bloc", MAX_NAME_SHEET, host.meta.name, StickerKind.Name) { host.setMeta(host.meta.copy(name = it)) }, keyboard = true)

    fun note() = show(textView("Règle en texte libre", "Ex. : volumes interdits", MAX_NOTE_SHEET, host.meta.note, StickerKind.Note) { host.setMeta(host.meta.copy(note = it)) }, keyboard = true)

    fun grade() {
        host.meta.grade?.let { lastSystem = it.system }
        show(gradeView(lastSystem))
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    private fun show(content: View, keyboard: Boolean = false) {
        val d = dialog ?: Dialog(ctx).also { d ->
            d.requestWindowFeature(Window.FEATURE_NO_TITLE)
            d.setContentView(root, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            d.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(MATCH_PARENT, WRAP_CONTENT)
                setDimAmount(0.25f)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            d.setOnDismissListener {
                dialog = null
                (root.parent as? ViewGroup)?.removeView(root)   // une autre fenêtre le reprendra
            }
            val r = ctx.dpf(24f)
            val top = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            root.background = LayerDrawable(arrayOf(
                GradientDrawable().apply { setColor(Palette.LINE); cornerRadii = top },
                GradientDrawable().apply { setColor(Palette.SURFACE); cornerRadii = top },
            )).apply { setLayerInset(1, 0, ctx.dp(1), 0, 0) }
            dialog = d
            d.show()
        }
        root.removeAllViews()
        root.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (keyboard) content.findViewWithTag<EditText>(FIELD)?.let { f ->
            f.setSelection(f.text.length)
            f.postDelayed({
                f.requestFocus()
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(f, 0)
            }, 120)
        }
        d.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
    }

    // ---- Briques communes ----

    private fun lp(w: Int, h: Int, weight: Float = 0f, start: Int = 0, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { marginStart = start; topMargin = top }

    /** Une feuille : sa poignée, son titre, ce qu'on lit à droite du titre, puis le corps. */
    private fun sheet(title: String, trailing: View, body: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(16), ctx.dp(1), ctx.dp(16), ctx.dp(20))
        addView(View(ctx).apply { background = shape(Palette.LINE, ctx.dpf(2f)) }, lp(ctx.dp(36), ctx.dp(4), top = ctx.dp(8)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ctx.label(title, 18f, Palette.TEXT, bold = true), lp(0, WRAP_CONTENT, 1f))
            addView(trailing)
        }, lp(MATCH_PARENT, ctx.dp(32), top = ctx.dp(20)).apply { bottomMargin = ctx.dp(12); marginStart = ctx.dp(2); marginEnd = ctx.dp(2) })
        addView(body, lp(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun done() = ctx.label("Terminé", 14f, Palette.TEXT_GRAD[0], bold = true).apply {
        setPadding(ctx.dp(4), ctx.dp(6), ctx.dp(4), ctx.dp(6))
        setOnClickListener { dismiss() }
    }

    private fun muted(text: String) = ctx.label(text, 13f, Palette.MUTED)

    private fun caption(text: String, aside: String = "") = LinearLayout(ctx).apply {
        addView(ctx.label(text.uppercase(), 12f, Palette.MUTED).apply { letterSpacing = 0.04f }, lp(0, WRAP_CONTENT, 1f))
        if (aside.isNotEmpty()) addView(ctx.label(aside, 12f, Palette.MUTED))
        setPadding(ctx.dp(2), 0, ctx.dp(2), 0)
    }

    private fun blend(base: Int, over: Int, f: Float) = Color.rgb(
        (Color.red(base) + (Color.red(over) - Color.red(base)) * f).roundToInt(),
        (Color.green(base) + (Color.green(over) - Color.green(base)) * f).roundToInt(),
        (Color.blue(base) + (Color.blue(over) - Color.blue(base)) * f).roundToInt(),
    )

    private val onFill = blend(Palette.RAISED, Palette.G1, 0.22f)

    /** Fond d'un choix : encadré de vert quand il est actif. */
    private fun choice(on: Boolean, radius: Float) = ripple(
        if (on) shape(onFill, radius, stroke = ctx.dp(2), strokeColor = Palette.G1) else shape(Palette.RAISED, radius, stroke = ctx.dp(2), strokeColor = Color.TRANSPARENT), radius,
    )

    private fun buttons(remove: () -> Unit) = LinearLayout(ctx).apply {
        val r = ctx.dpf(24f)
        fun button(text: String, fill: android.graphics.drawable.Drawable, color: Int, bold: Boolean, run: () -> Unit) = TextView(ctx).apply {
            this.text = text
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(color)
            typeface = android.graphics.Typeface.create("sans-serif-medium", if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            background = ripple(fill, r)
            setOnClickListener { run() }
        }
        addView(button("Retirer", shape(Palette.RAISED, r), Palette.TEXT, false, remove), lp(0, ctx.dp(48), 1f))
        addView(button("Terminé", gradientFill(r), Palette.ON_GRAD, true) { dismiss() }, lp(0, ctx.dp(48), 2f, start = ctx.dp(8)))
    }.also { it.layoutParams = lp(MATCH_PARENT, ctx.dp(48), top = ctx.dp(16)) }

    /** Retire l'information du bloc et de la photo, puis ferme. */
    private fun removeInfo(kind: StickerKind, clear: BlocMeta) {
        host.setMeta(clear)
        host.unplace(kind)
        dismiss()
    }

    // ---- Le plateau ----

    private fun trayView(): View {
        val m = host.meta
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(LinearLayout(ctx).apply {
            addView(tile("Nom", m.name.takeIf { it.isNotEmpty() }, "Ajouter un nom", null, host.isPlaced(StickerKind.Name)) {
                if (m.name.isNotEmpty()) host.place(StickerKind.Name)
                name()
            }, lp(0, ctx.dp(64), 1f))
            addView(tile("Cotation", m.grade?.display, "Choisir", m.grade?.color?.let { GRADE_RGB[it] }, host.isPlaced(StickerKind.Grade)) {
                if (m.grade != null) host.place(StickerKind.Grade)
                grade()
            }, lp(0, ctx.dp(64), 1f, start = ctx.dp(8)))
        })
        body.addView(caption("Règles", "Toucher pour poser ou retirer"), lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(16)).apply { bottomMargin = ctx.dp(8) })
        val chips = Rule.values().map { r ->
            val on = r in m.rules && host.isPlaced(StickerKind.OfRule(r))
            chip(r, r.label, on) { toggle(r, on) }
        } + chip(null, if (m.note.isNotEmpty() && host.isPlaced(StickerKind.Note)) m.note else "Texte libre…", m.note.isNotEmpty() && host.isPlaced(StickerKind.Note)) {
            if (m.note.isNotEmpty()) host.place(StickerKind.Note)
            note()
        }
        for ((i, pair) in chips.chunked(2).withIndex()) body.addView(LinearLayout(ctx).apply {
            addView(pair[0], lp(0, MATCH_PARENT, 1f))
            addView(pair.getOrNull(1) ?: View(ctx), lp(0, MATCH_PARENT, 1f, start = ctx.dp(8)))
        }, lp(MATCH_PARENT, ctx.dp(44), top = if (i == 0) 0 else ctx.dp(8)))
        return sheet("Autocollants", done(), body)
    }

    private fun toggle(rule: Rule, on: Boolean) {
        val kind = StickerKind.OfRule(rule)
        if (on) {
            host.setMeta(host.meta.withoutRule(rule))
            host.unplace(kind)
        } else {
            rule.excludes?.let { host.unplace(StickerKind.OfRule(it)) }
            host.setMeta(host.meta.withRule(rule))
            host.place(kind)
        }
        show(trayView())
    }

    /** Une case du plateau : ce que le bloc en dit, et si cela figure sur la photo. */
    private fun tile(title: String, value: String?, empty: String, swatch: Int?, onPhoto: Boolean, click: () -> Unit) = FrameLayout(ctx).apply {
        background = choice(onPhoto, ctx.dpf(20f))
        setOnClickListener { click() }
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(14), 0, ctx.dp(36), 0)
            addView(ctx.label(if (value != null && !onPhoto) "$title · pas sur la photo" else title, 12f, Palette.MUTED).apply { setSingleLine() })
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (swatch != null) addView(View(ctx).apply { background = shape(swatch, oval = true, stroke = ctx.dp(1), strokeColor = 0x330B0C10) }, lp(ctx.dp(12), ctx.dp(12)).apply { marginEnd = ctx.dp(6) })
                addView(ctx.label(value ?: empty, 15f, if (value != null) Palette.TEXT else Palette.MUTED, bold = value != null).apply {
                    setSingleLine()
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }, lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(2)))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (onPhoto) addView(TextView(ctx).apply {
            text = "✓"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape(Palette.G1, oval = true)
        }, FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(20), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = ctx.dp(12) })
    }

    /** Une règle (ou le texte libre quand `rule` est nul) : actif quand elle est posée sur la photo. */
    private fun chip(rule: Rule?, text: String, on: Boolean, click: () -> Unit) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
        background = choice(on, ctx.dpf(22f))
        setOnClickListener { click() }
        val icon = RuleIcon(ctx, rule).apply { background = if (on) onFill else Palette.RAISED }
        addView(ImageView(ctx).apply { setImageDrawable(icon) }, lp(ctx.dp(20), ctx.dp(20)).apply { marginEnd = ctx.dp(8) })
        addView(ctx.label(text, 13f, Palette.TEXT).apply {
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
    }

    // ---- Nom et texte libre ----

    private fun textView(title: String, hint: String, max: Int, value: String, kind: StickerKind, set: (String) -> Unit): View {
        val count = muted("${value.length} / $max")
        val field = EditText(ctx).apply {
            tag = FIELD
            setText(value)
            this.hint = hint
            setHintTextColor(Palette.MUTED)
            setTextColor(Palette.TEXT)
            textSize = 17f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(max))
            background = shape(Palette.RAISED, ctx.dpf(16f), stroke = ctx.dp(2), strokeColor = Palette.G1)
            setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
            setOnEditorActionListener { _, _, _ -> dismiss(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) {
                    count.text = "${s.length} / $max"
                    set(s.toString().trim())
                    if (s.isNotBlank()) host.place(kind) else host.unplace(kind)
                }
            })
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(field, lp(MATCH_PARENT, ctx.dp(52)))
            addView(buttons { removeInfo(kind, if (kind == StickerKind.Name) host.meta.copy(name = "") else host.meta.copy(note = "")) })
        }
        return sheet(title, count, body)
    }

    // ---- Cotation ----

    private fun gradeView(system: GradeSystem): View {
        val current = host.meta.grade
        val summary = muted(current?.display ?: "Aucune")
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(tabs(system), lp(MATCH_PARENT, ctx.dp(44)))
        body.addView(if (system == GradeSystem.COLOR) colors(current) else slider(system, summary), lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(16)))
        body.addView(buttons { removeInfo(StickerKind.Grade, host.meta.copy(grade = null)) })
        return sheet("Cotation", summary, body)
    }

    private fun tabs(system: GradeSystem) = LinearLayout(ctx).apply {
        background = shape(Palette.RAISED, ctx.dpf(22f))
        setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4))
        for (s in GradeSystem.values()) addView(TextView(ctx).apply {
            text = s.label
            textSize = 13f
            gravity = Gravity.CENTER
            val on = s == system
            setTextColor(if (on) Palette.TEXT else Palette.MUTED)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            background = if (on) shape(Palette.SURFACE, ctx.dpf(18f), stroke = ctx.dp(1), strokeColor = Palette.LINE) else null
            setOnClickListener {
                lastSystem = s
                show(gradeView(s))
            }
        }, lp(0, MATCH_PARENT, 1f))
    }

    private fun setGrade(g: Grade) {
        lastSystem = g.system
        host.setMeta(host.meta.copy(grade = g))
        host.place(StickerKind.Grade)
    }

    /** Arkose : six pastilles, puis un niveau de 1 à 5 facultatif (retoucher le niveau choisi l'enlève). */
    private fun colors(current: Grade?): View {
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(LinearLayout(ctx).apply {
            for (c in GRADE_COLORS) {
                val on = current?.color == c
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setOnClickListener {
                        setGrade(Grade(GradeSystem.COLOR, if (current?.color != null) c + (current.level?.let { "-$it" } ?: "") else c))
                        show(gradeView(GradeSystem.COLOR))
                    }
                    addView(FrameLayout(ctx).apply {
                        if (on) background = shape(Color.TRANSPARENT, oval = true, stroke = ctx.dp(2), strokeColor = Palette.TEXT)
                        addView(View(ctx).apply { background = shape(GRADE_RGB.getValue(c), oval = true, stroke = ctx.dp(1), strokeColor = 0x260B0C10) },
                            FrameLayout.LayoutParams(ctx.dp(40), ctx.dp(40), Gravity.CENTER))
                    }, lp(ctx.dp(48), ctx.dp(48)))
                    addView(ctx.label(c.replaceFirstChar { it.uppercase() }, 12f, if (on) Palette.TEXT else Palette.MUTED))
                }, lp(0, WRAP_CONTENT, 1f))
            }
        })
        body.addView(caption("Niveau dans la couleur", "Facultatif"), lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(16)).apply { bottomMargin = ctx.dp(8) })
        body.addView(LinearLayout(ctx).apply {
            alpha = if (current?.color == null) 0.4f else 1f
            for (n in 1..5) addView(TextView(ctx).apply {
                text = n.toString()
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(Palette.TEXT)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                val on = current?.level == n
                background = choice(on, ctx.dpf(22f))
                setOnClickListener {
                    val color = current?.color ?: return@setOnClickListener
                    setGrade(Grade(GradeSystem.COLOR, if (on) color else "$color-$n"))
                    show(gradeView(GradeSystem.COLOR))
                }
            }, lp(0, MATCH_PARENT, 1f, start = if (n > 1) ctx.dp(8) else 0))
        }, lp(MATCH_PARENT, ctx.dp(44)))
        body.addView(ctx.label("6 couleurs, de la plus facile à la plus dure", 12f, Palette.MUTED), lp(WRAP_CONTENT, WRAP_CONTENT, top = ctx.dp(12)).apply { marginStart = ctx.dp(2) })
        return body
    }

    /** Fontainebleau et V : un curseur sur les valeurs dans l'ordre, la valeur en grand au-dessus, les extrêmes aux deux bouts. */
    private fun slider(system: GradeSystem, summary: TextView): View {
        val values = system.values
        val current = host.meta.grade?.takeIf { it.system == system }
        val big = ctx.label(current?.display ?: "Choisir", 34f, if (current != null) Palette.TEXT else Palette.MUTED, bold = true).apply { gravity = Gravity.CENTER }
        val seek = SeekBar(ctx).apply {
            max = values.lastIndex
            progress = values.indexOf(current?.value).takeIf { it >= 0 } ?: values.indexOf(if (system == GradeSystem.FONT) "6A" else "V4")
            setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
            splitTrack = false
            progressDrawable = LayerDrawable(arrayOf(
                shape(Palette.RAISED, ctx.dpf(3f)),
                ClipDrawable(gradientFill(ctx.dpf(3f)), Gravity.START, ClipDrawable.HORIZONTAL),
            )).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
                for (i in 0..1) { setLayerHeight(i, ctx.dp(6)); setLayerGravity(i, Gravity.CENTER_VERTICAL) }
            }
            thumb = shape(Color.WHITE, oval = true, stroke = ctx.dp(2), strokeColor = Palette.G1).apply { setSize(ctx.dp(28), ctx.dp(28)) }
            thumbOffset = ctx.dp(14)
        }
        fun commit(i: Int) {
            val g = Grade(system, values[i])
            big.text = g.display
            big.setTextColor(Palette.TEXT)
            summary.text = g.display
            if (host.meta.grade != g) setGrade(g)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) commit(p) }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        // Poser le doigt sur la valeur de départ ne change pas le curseur : on la retient au relâchement.
        seek.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) commit(seek.progress)
            false
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(big, lp(MATCH_PARENT, WRAP_CONTENT))
            addView(seek, lp(MATCH_PARENT, ctx.dp(44), top = ctx.dp(8)))
            addView(LinearLayout(ctx).apply {
                setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
                addView(ctx.label(values.first(), 12f, Palette.MUTED), lp(0, WRAP_CONTENT, 1f))
                addView(ctx.label(values.last(), 12f, Palette.MUTED))
            }, lp(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private companion object {
        const val FIELD = "champ"
        const val MAX_NOTE_SHEET = 28
        const val MAX_NAME_SHEET = 32
    }
}
