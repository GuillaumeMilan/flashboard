package fr.pwall

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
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
                setDimAmount(Palette.SCRIM)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            d.setOnDismissListener {
                dialog = null
                (root.parent as? ViewGroup)?.removeView(root)   // une autre fenêtre le reprendra
            }
            d.window?.setWindowAnimations(android.R.style.Animation_InputMethod)   // la feuille monte du bas
            root.background = ctx.topSurface()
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
            }, Motion.FAST)
        }
        d.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
    }

    // ---- Briques communes ----

    private fun lp(w: Int, h: Int, weight: Float = 0f, start: Int = 0, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { marginStart = start; topMargin = top }

    /** Une feuille : sa poignée, son titre, ce qu'on lit à droite du titre, puis le corps. */
    private fun sheet(title: String, trailing: View?, body: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        clipToPadding = false
        setPadding(ctx.dp(Dim.S4), 0, ctx.dp(Dim.S4), ctx.dp(Dim.S6))
        addView(View(ctx).apply { background = shape(Palette.LINE, ctx.dpf(2f)) }, lp(ctx.dp(32), ctx.dp(4), top = ctx.dp(Dim.S4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        // La rangée du titre fait la hauteur d'un bouton : ses marges sont réduites d'autant.
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ctx.label(title, Type.TITLE, Palette.TEXT, bold = true).apply { letterSpacing = -0.01f }, lp(0, WRAP_CONTENT, 1f))
            if (trailing != null) addView(trailing)
        }, lp(MATCH_PARENT, ctx.dp(Dim.CONTROL), top = ctx.dp(10)).apply {
            bottomMargin = ctx.dp(6)
            // Le libellé d'un bouton texte s'aligne sur le bord de la feuille ; sa zone de pression déborde.
            if (trailing?.isClickable == true) marginEnd = -ctx.dp(Dim.S3)
        })
        addView(body, lp(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun done() = ctx.textButton("Terminé", Palette.ACCENT_TEXT) { dismiss() }

    private fun muted(text: String, sp: Float = Type.LABEL) = ctx.label(text, sp, Palette.MUTED)

    private fun caption(text: String, aside: String) = LinearLayout(ctx).apply {
        addView(muted(text.uppercase(), Type.CAPTION).apply { letterSpacing = 0.04f }, lp(0, WRAP_CONTENT, 1f))
        addView(muted(aside, Type.CAPTION))
    }

    private fun captionLp() = lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(Dim.S4)).apply { bottomMargin = ctx.dp(Dim.S2) }

    private val pillRadius get() = ctx.dpf(Dim.CONTROL / 2f)

    private fun buttons(remove: () -> Unit) = LinearLayout(ctx).apply {
        addView(ctx.pill("Retirer", bold = false, action = remove), lp(0, ctx.dp(Dim.CONTROL), 1f))
        addView(ctx.pill("Terminé", primary = true) { dismiss() }, lp(0, ctx.dp(Dim.CONTROL), 2f, start = ctx.dp(Dim.S2)))
    }.also { it.layoutParams = lp(MATCH_PARENT, ctx.dp(Dim.CONTROL), top = ctx.dp(Dim.S4)) }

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
            }, lp(0, ctx.dp(Dim.TILE), 1f))
            addView(tile("Cotation", m.grade?.display, "Choisir", m.grade?.color?.let { GRADE_RGB[it] }, host.isPlaced(StickerKind.Grade)) {
                if (m.grade != null) host.place(StickerKind.Grade)
                grade()
            }, lp(0, ctx.dp(Dim.TILE), 1f, start = ctx.dp(Dim.S2)))
        })
        body.addView(caption("Règles", "Toucher pour poser ou retirer"), captionLp())
        val chips = Rule.values().map { r ->
            val on = r in m.rules && host.isPlaced(StickerKind.OfRule(r))
            chip(r, r.label, on) { toggle(r, on) }
        } + chip(null, if (m.note.isNotEmpty() && host.isPlaced(StickerKind.Note)) m.note else "Texte libre…", m.note.isNotEmpty() && host.isPlaced(StickerKind.Note)) {
            if (m.note.isNotEmpty()) host.place(StickerKind.Note)
            note()
        }
        for ((i, pair) in chips.chunked(2).withIndex()) body.addView(LinearLayout(ctx).apply {
            addView(pair[0], lp(0, MATCH_PARENT, 1f))
            addView(pair.getOrNull(1) ?: View(ctx), lp(0, MATCH_PARENT, 1f, start = ctx.dp(Dim.S2)))
        }, lp(MATCH_PARENT, ctx.dp(Dim.CONTROL), top = if (i == 0) 0 else ctx.dp(Dim.S2)))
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
        background = ctx.choice(onPhoto, ctx.dpf(Dim.R_M))
        setOnClickListener { click() }
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(Dim.S3 + Dim.STROKE_SELECT), 0, ctx.dp(40), 0)
            addView(muted(if (value != null && !onPhoto) "$title · pas sur la photo" else title, Type.CAPTION).apply { setSingleLine() })
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (swatch != null) addView(View(ctx).apply { background = swatch(swatch) }, lp(ctx.dp(12), ctx.dp(12)).apply { marginEnd = ctx.dp(Dim.S2) })
                addView(ctx.label(value ?: empty, Type.BODY, if (value != null) Palette.TEXT else Palette.MUTED, bold = value != null).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                })
            }, lp(MATCH_PARENT, WRAP_CONTENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (onPhoto) addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_check)
            imageTintList = ColorStateList.valueOf(Palette.SURFACE)
            background = shape(Palette.ACCENT, oval = true)
            setPadding(ctx.dp(2), ctx.dp(2), ctx.dp(2), ctx.dp(2))
        }, FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(20), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = ctx.dp(Dim.S3) })
    }

    private fun swatch(color: Int) = shape(color, oval = true, stroke = ctx.dp(Dim.STROKE_LINE), strokeColor = Palette.SWATCH_EDGE)

    /** Une règle (ou le texte libre quand `rule` est nul) : actif quand elle est posée sur la photo. */
    private fun chip(rule: Rule?, text: String, on: Boolean, click: () -> Unit) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(Dim.S3), 0, ctx.dp(Dim.S3), 0)
        background = ctx.choice(on, pillRadius)
        setOnClickListener { click() }
        addView(ImageView(ctx).apply { setImageDrawable(RuleIcon(ctx, rule)) }, lp(ctx.dp(Dim.ICON_S), ctx.dp(Dim.ICON_S)).apply { marginEnd = ctx.dp(Dim.S2) })
        addView(ctx.label(text, Type.LABEL, Palette.TEXT).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        })
    }

    // ---- Nom et texte libre ----

    private fun textView(title: String, hint: String, max: Int, value: String, kind: StickerKind, set: (String) -> Unit): View {
        val count = muted("${value.length} / $max", Type.CAPTION)
        val field = EditText(ctx).apply {
            tag = FIELD
            setText(value)
            this.hint = hint
            setHintTextColor(Palette.MUTED)
            setTextColor(Palette.TEXT)
            textSize = Type.BODY
            // L'indication est en moyen, la saisie en gras.
            fun face(empty: Boolean) { typeface = if (empty) Type.MEDIUM else Type.BOLD }
            face(value.isEmpty())
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(max))
            fun edge(focused: Boolean) = shape(
                Palette.RAISED, ctx.dpf(Dim.R_M),
                stroke = ctx.dp(Dim.STROKE_SELECT), strokeColor = if (focused) Palette.ACCENT else Color.TRANSPARENT,
            )
            background = edge(false)
            setOnFocusChangeListener { _, focused -> background = edge(focused) }
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(Dim.S4), 0, ctx.dp(Dim.S4), 0)
            setOnEditorActionListener { _, _, _ -> dismiss(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) {
                    face(s.isEmpty())
                    count.text = "${s.length} / $max"
                    set(s.toString().trim())
                    if (s.isNotBlank()) host.place(kind) else host.unplace(kind)
                }
            })
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(field, lp(MATCH_PARENT, ctx.dp(Dim.CONTROL)))
            addView(count, lp(WRAP_CONTENT, WRAP_CONTENT, top = ctx.dp(Dim.S1)).apply { gravity = Gravity.END; marginEnd = ctx.dp(Dim.S4) })
            addView(buttons { removeInfo(kind, if (kind == StickerKind.Name) host.meta.copy(name = "") else host.meta.copy(note = "")) })
        }
        return sheet(title, null, body)
    }

    // ---- Cotation ----

    private fun gradeView(system: GradeSystem): View {
        val current = host.meta.grade
        val summary = muted(current?.display ?: "Aucune")
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(tabs(system), lp(MATCH_PARENT, ctx.dp(Dim.CONTROL)))
        body.addView(if (system == GradeSystem.COLOR) colors(current) else slider(system, summary), lp(MATCH_PARENT, WRAP_CONTENT, top = ctx.dp(Dim.S4)))
        body.addView(buttons { removeInfo(StickerKind.Grade, host.meta.copy(grade = null)) })
        return sheet("Cotation", summary, body)
    }

    /** Boutons segmentés : un filet autour et entre les segments, le choisi teinté et coché. */
    private fun tabs(system: GradeSystem) = LinearLayout(ctx).apply {
        val line = ctx.dp(Dim.STROKE_LINE)
        background = shape(Palette.SURFACE, pillRadius, stroke = line, strokeColor = Palette.LINE)
        clipToOutline = true
        setPadding(line, line, line, line)
        for ((i, s) in GradeSystem.values().withIndex()) {
            if (i > 0) addView(View(ctx).apply { setBackgroundColor(Palette.LINE) }, lp(line, MATCH_PARENT))
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER
                val on = s == system
                background = ripple(shape(if (on) blend(Palette.RAISED, Palette.ACCENT) else Color.TRANSPARENT), 0f)
                setPadding(ctx.dp(Dim.S2), 0, ctx.dp(Dim.S2), 0)
                if (on) addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_check)
                    imageTintList = ColorStateList.valueOf(Palette.TEXT)
                }, lp(ctx.dp(18), ctx.dp(18)).apply { marginEnd = ctx.dp(Dim.S1) })
                addView(ctx.label(s.label, Type.LABEL, Palette.TEXT).apply { setSingleLine() })
                setOnClickListener {
                    lastSystem = s
                    show(gradeView(s))
                }
            }, lp(WRAP_CONTENT, MATCH_PARENT, 1f))
        }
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
                        if (on) background = shape(Color.TRANSPARENT, oval = true, stroke = ctx.dp(Dim.STROKE_SELECT), strokeColor = Palette.TEXT)
                        addView(View(ctx).apply { background = swatch(GRADE_RGB.getValue(c)) }, FrameLayout.LayoutParams(ctx.dp(36), ctx.dp(36), Gravity.CENTER))
                    }, lp(ctx.dp(Dim.CONTROL), ctx.dp(Dim.CONTROL)))
                    addView(ctx.label(c.replaceFirstChar { it.uppercase() }, Type.CAPTION, if (on) Palette.TEXT else Palette.MUTED))
                }, lp(0, WRAP_CONTENT, 1f))
            }
        })
        body.addView(caption("Niveau dans la couleur", "Facultatif"), captionLp())
        body.addView(LinearLayout(ctx).apply {
            alpha = if (current?.color == null) Palette.DISABLED else 1f
            for (n in 1..5) addView(ctx.label(n.toString(), Type.BODY, Palette.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                val on = current?.level == n
                background = ctx.choice(on, pillRadius)
                setOnClickListener {
                    val color = current?.color ?: return@setOnClickListener
                    setGrade(Grade(GradeSystem.COLOR, if (on) color else "$color-$n"))
                    show(gradeView(GradeSystem.COLOR))
                }
            }, lp(0, MATCH_PARENT, 1f, start = if (n > 1) ctx.dp(Dim.S2) else 0))
        }, lp(MATCH_PARENT, ctx.dp(Dim.CONTROL)))
        body.addView(muted("6 couleurs, de la plus facile à la plus dure", Type.CAPTION), lp(WRAP_CONTENT, WRAP_CONTENT, top = ctx.dp(Dim.S3)))
        return body
    }

    /** Fontainebleau et V : un curseur sur les valeurs dans l'ordre, la valeur en grand au-dessus, les extrêmes aux deux bouts. */
    private fun slider(system: GradeSystem, summary: TextView): View {
        val values = system.values
        val current = host.meta.grade?.takeIf { it.system == system }
        val big = ctx.label(current?.display ?: "Choisir", Type.VALUE, if (current != null) Palette.TEXT else Palette.MUTED, bold = true).apply { gravity = Gravity.CENTER }
        val side = ctx.dp(14)
        val seek = SeekBar(ctx).apply {
            max = values.lastIndex
            progress = values.indexOf(current?.value).takeIf { it >= 0 } ?: values.indexOf(if (system == GradeSystem.FONT) "6A" else "V4")
            setPadding(side, 0, side, 0)
            splitTrack = false
            background = null   // pas de halo autour de la poignée
            progressDrawable = SliderTrack(ctx)
            thumb = SliderHandle(ctx)
            thumbOffset = thumb.intrinsicWidth / 2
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
            addView(seek, lp(MATCH_PARENT, ctx.dp(Dim.SLIDER_HANDLE_H), top = ctx.dp(Dim.S2)))
            addView(LinearLayout(ctx).apply {
                setPadding(side, 0, side, 0)
                addView(muted(values.first(), Type.CAPTION), lp(0, WRAP_CONTENT, 1f))
                addView(muted(values.last(), Type.CAPTION))
            }, lp(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private companion object {
        const val FIELD = "champ"
        const val MAX_NOTE_SHEET = 28
        const val MAX_NAME_SHEET = 32
    }
}
