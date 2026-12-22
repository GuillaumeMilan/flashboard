package fr.pwall

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Un contour à afficher : son tracé en coordonnées photo, sa couleur et s'il est sélectionné. */
class Shape(val path: Path, val color: Int, val selected: Boolean)

/** La photo du mur (zoom et déplacement aux doigts), les prises du bloc par-dessus et leurs effets. */
class WallView(ctx: Context) : View(ctx) {
    var onTap: ((Float, Float) -> Unit)? = null
    /** Un autocollant touché sans le bouger. */
    var onStickerTap: ((Sticker) -> Unit)? = null
    /** Un appui long sur un autocollant, sans le bouger. */
    var onStickerLongPress: ((Sticker) -> Unit)? = null
    /** Un autocollant lâché ailleurs que sur la corbeille : tous les autocollants, à leur nouvelle place. */
    var onStickersChange: ((List<Sticker>) -> Unit)? = null
    /** Un autocollant lâché sur la corbeille : tel qu'il était avant d'être pris. */
    var onStickerTrash: ((Sticker) -> Unit)? = null
    private var reading = false
    private val density = ctx.resources.displayMetrics.density
    private val overlap = Fx.OVERLAP_DP * density
    private var photo: Bitmap? = null
    private var shapes: List<Shape> = emptyList()
    private val matrix = Matrix()
    private val inverse = Matrix()
    private val values = FloatArray(9)
    private val point = FloatArray(2)
    private val rect = RectF()
    private val area = RectF()
    private var fitScale = 1f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // Pinceau « éclairé » : la photo en shader, pour remplir un contour sans clip (en coordonnées photo).
    private val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val veil = Paint().apply { color = (Fx.VEIL * 255).roundToInt() shl 24 }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val stroke = Paint(halo)
    private val measure = PathMeasure()
    private val segment = Path()

    private val cloth = Cloth(density)
    private val particles = Particles(density)
    private val sheen = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        val a = (Fx.SHEEN_ALPHA * 255).roundToInt() shl 24
        val colors = intArrayOf(
            Palette.G1 and 0xFFFFFF, a or (Palette.G1 and 0xFFFFFF), a or (Palette.G2 and 0xFFFFFF),
            a or (Palette.G3 and 0xFFFFFF), Palette.G3 and 0xFFFFFF,
        )
        shader = LinearGradient(0f, 0f, 1f, 0f, colors, floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f), Shader.TileMode.CLAMP)
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        shader = SweepGradient(0f, 0f, intArrayOf(Palette.G1, Palette.G2, Palette.G3, Palette.G1), floatArrayOf(0f, 0.33f, 0.66f, 1f))
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.SURFACE }

    // Horloge des animations, en secondes : elle n'avance que pendant les images animées.
    private var time = 0f
    private var last = 0L
    private var running = false
    private val tick = Runnable { frame() }
    private var busy = false
    private var sheenWanted = false
    private var busyUntil = 0f
    private var analysing = false
    private var analysisX = 0f
    private var analysisY = 0f
    private var analysisStart = 0f
    private var growing: Path? = null
    private var growStart = 0f
    private val painter = StickerPainter(ctx)
    private var stickers: List<Sticker> = emptyList()
    private var stickerMeta = BlocMeta()
    private var stickerStyle = 0
    private var drag: Drag? = null
    private var longPressed = false   // l'appui long a pris le geste : la suite est ignorée
    private val longPress = Runnable {
        val d = drag ?: return@Runnable
        if (d.active) return@Runnable
        drag = null
        longPressed = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
        onStickerLongPress?.invoke(d.start)
    }
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val trashFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trashBand = Paint()
    private val trashIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_delete)!!.mutate()
    private val guideLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val guidePath = Path()
    private val body = Path()
    private val turn = Matrix()
    private val outline = RectF()
    // Réarrangement : ce qu'il reste à parcourir à chaque autocollant, en fraction de la photo.
    private val glide = HashMap<StickerKind, PointF>()
    private var veilLevel = 1f      // 1 : voile et prises éclairées (édition), 0 : photo nue (lecture)

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            matrix.getValues(values)
            val cur = values[Matrix.MSCALE_X]
            val f = (cur * d.scaleFactor).coerceIn(fitScale * MIN_ZOOM, fitScale * MAX_ZOOM) / cur
            matrix.postScale(f, f, d.focusX, d.focusY)
            invalidate()
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            matrix.postTranslate(-dx, -dy)
            invalidate()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val p = photo ?: return true
            if (cloth.unfolding || !matrix.invert(inverse)) return true
            point[0] = e.x
            point[1] = e.y
            inverse.mapPoints(point)
            if (point[0] >= 0 && point[1] >= 0 && point[0] < p.width && point[1] < p.height) onTap?.invoke(point[0], point[1])
            return true
        }
    })

    /** Un autocollant tenu au doigt : `start` est l'état d'avant, `current` celui qu'on voit. */
    private class Drag(val start: Sticker, val content: StickerContent) {
        var current = start
        var moved = false
        var pinched = false
        var hot = false
        var armed = false   // la corbeille ne s'active que si le doigt vient d'ailleurs
        var shownAt = 0L   // apparition de la corbeille, pour son fondu
        var baseX = 0f; var baseY = 0f; var baseScale = 1f; var baseRotation = 0f   // centre en pixels photo
        var baseCx = 0f; var baseCy = 0f; var baseDist = 0f; var baseAngle = 0f    // doigts, en pixels écran
        var turning = false   // deux doigts posés
        var lastX = 0f; var lastY = 0f; var lastTime = 0L; var speed = 0f   // vitesse des doigts, en dp/s
        var preview: List<Sticker>? = null   // les autres tels que la pile les range pendant le geste
        var corner: Corner? = null
        var slot: Pair<Float, Float>? = null
        var guides: List<Guide> = emptyList()
        var catches: Set<Catch> = emptySet()
        val active get() = moved || pinched
    }

    /** Les autocollants à montrer, avec ce qu'ils disent (`meta`) et le style du bloc. */
    fun showStickers(list: List<Sticker>, meta: BlocMeta, style: Int) {
        // Une pile qui se referme ou s'écarte s'anime ; un autocollant dont le texte change, lui, saute à sa place.
        glideFrom(stickers, list.filter { s ->
            s.dock != null && stickerContent(s.kind, meta)?.text == stickerContent(s.kind, stickerMeta)?.text
        })
        drag?.preview = null
        stickers = list
        stickerMeta = meta
        stickerStyle = style
        if (drag != null && list.none { it.kind == drag?.start?.kind }) drag = null
        invalidate()
    }

    /** Nouvelle photo : elle se déplie comme une feuille plissée. */
    fun setPhoto(bmp: Bitmap) {
        photo = bmp
        drag = null
        glide.clear()
        photoPaint.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        fit()
        cloth.reset()
        cloth.unfold(time)
        busyUntil = time + Fx.UNFOLD_BUSY_S
        analysing = false
        growing = null
        kick()
        invalidate()
    }

    /** Retour à l'accueil : plus de photo, de prises ni d'effets. */
    fun clear() {
        photo = null
        photoPaint.shader = null
        shapes = emptyList()
        stickers = emptyList()
        drag = null
        glide.clear()
        cloth.reset()
        particles.clear()
        busy = false
        busyUntil = 0f
        analysing = false
        growing = null
        invalidate()
    }

    fun show(shapes: List<Shape>) {
        this.shapes = shapes
        invalidate()
    }

    /** Mode lecture : sans voile, seuls les contours colorés restent. L'export (`snapshot`) garde le rendu d'édition. */
    fun setReading(on: Boolean, animate: Boolean = true) {
        reading = on
        if (!animate) veilLevel = veilTarget()
        kick()
        invalidate()
    }

    private fun veilTarget() = if (reading) 0f else 1f

    fun setBusy(busy: Boolean) {
        if (busy) sheenWanted = !analysing   // décidé au début du travail : pas de reflet pour l'analyse d'un toucher
        this.busy = busy
        if (busy) kick()
    }

    /** Début d'une analyse au point (x, y) de la photo : onde de tissu, particules en orbite et anneau. */
    fun analysing(x: Float, y: Float) {
        analysing = true
        analysisX = x
        analysisY = y
        analysisStart = time
        cloth.ripple(x, y, time)
        kick()
    }

    fun clearAnalysing() {
        analysing = false
    }

    /** Une prise vient d'apparaître : son contour se trace et une gerbe de sa couleur en part. */
    fun burst(path: Path, color: Int) {
        growing = path
        growStart = time
        measure.setPath(path, true)
        val len = measure.length
        if (len > 0f) {
            path.computeBounds(rect, true)
            val cx = rect.centerX()
            val cy = rect.centerY()
            for (k in 0 until Fx.BURST_COUNT) {
                measure.getPosTan(len * Math.random().toFloat(), point, null)
                val ang = atan2(point[1] - cy, point[0] - cx) + rnd(-0.5f..0.5f)
                val v = rnd(Fx.BURST_SPEED) * density
                matrix.mapPoints(point)
                val rgb = if (Math.random() < Fx.BURST_WHITE) Palette.SURFACE else color
                particles.emit(point[0], point[1], cos(ang) * v, sin(ang) * v, rgb)
            }
        }
        kick()
        invalidate()
    }

    /** La photo à sa résolution, avec les prises, sans effets. */
    fun snapshot(): Bitmap? {
        val p = photo ?: return null
        val bmp = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        paint(Canvas(bmp), Matrix(), min(p.width, p.height) / 400f, false)
        return bmp
    }

    private fun fit() {
        val p = photo ?: return
        val availH = height - overlap
        if (width == 0 || availH <= 0f) return
        fitScale = min(width.toFloat() / p.width, availH / p.height)
        matrix.reset()
        matrix.postScale(fitScale, fitScale)
        matrix.postTranslate((width - p.width * fitScale) / 2, (availH - p.height * fitScale) / 2)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = fit()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (stickerTouch(e)) return true
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    /** Pixels écran par pixel photo. */
    private fun viewScale(): Float {
        matrix.getValues(values)
        return values[Matrix.MSCALE_X]
    }

    /**
     * « Le premier doigt décide » : un toucher qui commence sur un autocollant le déplace (un second doigt le
     * redimensionne et le tourne) et les détecteurs de la photo ne voient rien ; ailleurs, rien ne change pour eux.
     * Vrai si l'événement est pris.
     */
    private fun stickerTouch(e: MotionEvent): Boolean {
        val p = photo
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            removeCallbacks(longPress)
            longPressed = false
            drag = null
            if (p == null || cloth.unfolding || !matrix.invert(inverse)) return false   // en lecture aussi : un autocollant se touche toujours
            point[0] = e.x
            point[1] = e.y
            inverse.mapPoints(point)
            val view = viewScale()
            val area = width * (height - overlap)
            for (s in stickers.asReversed()) {
                val content = stickerContent(s.kind, stickerMeta) ?: continue
                if (!painter.hit(content, s, p.width, p.height, view, density, area, point[0], point[1])) continue
                drag = Drag(s, content).also {
                    rebase(it, e, -1, p)
                    it.lastTime = e.eventTime
                    it.armed = !onTrash(e.x, e.y)
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            return false
        }
        if (longPressed) return true
        val d = drag ?: return false
        if (p == null) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                rebase(d, e, -1, p)
            }
            MotionEvent.ACTION_POINTER_UP -> rebase(d, e, e.actionIndex, p)
            MotionEvent.ACTION_MOVE -> dragTo(d, e, p)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                drag = null
                release(d, p)
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                drag = null
                glideFrom(d.preview ?: stickers, stickers)
            }
        }
        invalidate()
        return true
    }

    private fun release(d: Drag, p: Bitmap) {
        if (!d.active) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onStickerTap?.invoke(d.start)
            return
        }
        val layout = painter.layout(stickerMeta, p.width, p.height)
        val shown = d.preview ?: stickers
        val next = if (d.hot) layout.remove(shown, d.start.kind) else layout.release(shown, d.current)
        glideFrom(shown.map { if (it.kind == d.current.kind) d.current else it }, next)
        stickers = next   // déjà à l'écran : `showStickers` n'a plus rien à animer
        if (d.hot) onStickerTrash?.invoke(d.start) else onStickersChange?.invoke(next)
    }

    /** Fait partir chaque autocollant de `to` de là où `from` le montrait. */
    private fun glideFrom(from: List<Sticker>, to: List<Sticker>) {
        for (s in to) {
            val old = from.firstOrNull { it.kind == s.kind } ?: continue
            if (old.x == s.x && old.y == s.y) continue
            val o = glide.getOrPut(s.kind) { PointF() }
            o.offset(old.x - s.x, old.y - s.y)
            kick()
        }
    }

    private fun stepGlide(p: Bitmap, dt: Float) {
        val keep = exp(-dt / GLIDE_TAU)
        val unit = StickerPainter.stickerUnit(p.width, p.height)
        val it = glide.values.iterator()
        while (it.hasNext()) {
            val o = it.next()
            o.set(o.x * keep, o.y * keep)
            if (abs(o.x) * p.width + abs(o.y) * p.height < GLIDE_END * unit) it.remove()
        }
    }

    /** Les deux premiers doigts encore posés (sans `skip`) : leur milieu, leur écart et leur angle. */
    private fun fingers(e: MotionEvent, skip: Int) = (0 until e.pointerCount).filter { it != skip }.take(2)

    /** Repart de l'état actuel quand le nombre de doigts change : rien ne saute. */
    private fun rebase(d: Drag, e: MotionEvent, skip: Int, p: Bitmap) {
        val f = fingers(e, skip)
        if (f.isEmpty()) return
        d.baseCx = f.map { e.getX(it) }.average().toFloat()
        d.baseCy = f.map { e.getY(it) }.average().toFloat()
        d.baseX = d.current.x * p.width
        d.baseY = d.current.y * p.height
        d.baseScale = d.current.scale
        d.baseRotation = d.current.rotation
        d.baseDist = 0f
        d.turning = f.size == 2
        d.lastX = d.baseCx   // le milieu des doigts saute quand leur nombre change : ce n'est pas un mouvement
        d.lastY = d.baseCy
        if (f.size == 2) {
            val dx = e.getX(f[1]) - e.getX(f[0])
            val dy = e.getY(f[1]) - e.getY(f[0])
            d.baseDist = max(1f, hypot(dx, dy))
            d.baseAngle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            d.pinched = true
        }
    }

    private fun dragTo(d: Drag, e: MotionEvent, p: Bitmap) {
        val f = fingers(e, -1)
        if (f.isEmpty()) return
        val cx = f.map { e.getX(it) }.average().toFloat()
        val cy = f.map { e.getY(it) }.average().toFloat()
        if (e.eventTime > d.lastTime) {
            val v = hypot(cx - d.lastX, cy - d.lastY) / density / (e.eventTime - d.lastTime) * 1000f
            d.speed = d.speed * 0.6f + v * 0.4f
            d.lastTime = e.eventTime
        }
        d.lastX = cx
        d.lastY = cy
        if (!d.active) {
            if (hypot(cx - d.baseCx, cy - d.baseCy) < slop) return
            d.moved = true
            removeCallbacks(longPress)
        }
        val view = viewScale()
        var scale = d.baseScale
        var rotation = d.baseRotation
        if (f.size == 2 && d.baseDist > 0f) {
            val dx = e.getX(f[1]) - e.getX(f[0])
            val dy = e.getY(f[1]) - e.getY(f[0])
            scale = (d.baseScale * hypot(dx, dy) / d.baseDist).coerceIn(Sticker.MIN_SCALE, Sticker.MAX_SCALE)
            rotation = StickerLayout.snapRotation(Sticker.turn(d.baseRotation + Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() - d.baseAngle))
        }
        val raw = d.current.copy(
            x = (d.baseX + (cx - d.baseCx) / view) / p.width, y = (d.baseY + (cy - d.baseCy) / view) / p.height,
            scale = scale, rotation = rotation,
        )
        val reach = onTrash(cx, cy)
        if (!reach) d.armed = true
        val hot = d.armed && reach
        if (hot != d.hot) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)   // une vibration à l'entrée et à la sortie
        d.hot = hot
        arrange(d, raw, p, view)
    }

    /** Range le geste en cours : le coin, à défaut les repères ; les autres s'écartent ou se referment. */
    private fun arrange(d: Drag, raw: Sticker, p: Bitmap, view: Float) {
        val unit = StickerPainter.stickerUnit(p.width, p.height)
        val step = painter.layout(stickerMeta, p.width, p.height).drag(
            stickers, raw, d.start.dock, d.pinched, d.turning, d.hot, d.speed > SNAP_SPEED, SNAP_REACH * density / (view * unit),
        )
        glideFrom(d.preview ?: stickers, step.stickers.filter { it.kind != raw.kind })
        glide.remove(raw.kind)
        d.preview = step.stickers
        d.current = step.held
        d.corner = step.corner
        d.slot = step.slot
        d.guides = step.guides
        if (!d.catches.containsAll(step.catches)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        d.catches = step.catches
    }

    private fun trashX() = width / 2f
    private fun trashY() = height - overlap - (TRASH_MARGIN + TRASH_SIZE / 2) * density
    private fun onTrash(x: Float, y: Float) = hypot(x - trashX(), y - trashY()) < TRASH_REACH * density

    private fun isBusy() = busy || analysing || time < busyUntil

    private fun animating() = photo != null && (isBusy() || particles.any() || cloth.active || growing != null || veilLevel != veilTarget() || glide.isNotEmpty())

    private fun kick() {
        if (running) return
        running = true
        last = 0L
        postOnAnimation(tick)
    }

    private fun frame() {
        val p = photo
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else min(0.05f, (now - last) / 1000f)
        last = now
        time += dt
        if (growing != null && time - growStart >= Fx.DRAW_IN_S) growing = null
        val target = veilTarget()
        val step = dt / Fx.VEIL_FADE_S
        veilLevel = if (veilLevel < target) min(target, veilLevel + step) else max(target, veilLevel - step)
        if (p != null) {
            stepGlide(p, dt)
            cloth.update(time, matrix, p.width, p.height, min(width, height).toFloat())
            updateAreas(p)
            point[0] = analysisX
            point[1] = analysisY
            matrix.mapPoints(point)
            particles.step(dt, isBusy(), area, analysing, point[0], point[1])
        }
        invalidate()
        if (animating()) postOnAnimation(tick) else running = false
    }

    private fun updateAreas(p: Bitmap) {
        matrix.getValues(values)
        val s = values[Matrix.MSCALE_X]
        rect.set(values[Matrix.MTRANS_X], values[Matrix.MTRANS_Y], values[Matrix.MTRANS_X] + p.width * s, values[Matrix.MTRANS_Y] + p.height * s)
        area.set(rect)
        if (!area.intersect(0f, 0f, width.toFloat(), height - overlap)) area.setEmpty()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        removeCallbacks(longPress)
        running = false
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (animating()) kick()
    }

    override fun onDraw(canvas: Canvas) {
        paint(canvas, matrix, density, true)
        drawGuides(canvas)
        drawTrash(canvas)
    }

    /** Une scène : photo, prises, puis effets si `fx`. Sert à l'écran (unité = 1 dp) comme à l'export (unité liée à la photo). */
    private fun paint(c: Canvas, m: Matrix, unit: Float, fx: Boolean) {
        val p = photo ?: return
        if (fx) {
            cloth.update(time, m, p.width, p.height, min(width, height).toFloat())
            updateAreas(p)
            cloth.drawPhoto(c, p, m, bitmapPaint)
            cloth.foldShading(c)
            cloth.rippleShading(c)
        } else {
            c.save()
            c.concat(m)
            c.drawBitmap(p, 0f, 0f, bitmapPaint)
            c.restore()
        }
        if (!(fx && cloth.unfolding)) {
            drawHolds(c, p, m, unit, fx)
            drawStickers(c, p, m, fx)
        }
        if (!fx) return
        // Le reflet coloré accompagne un travail long (arrivée de la photo, image exportée) ; pour un toucher, les particules suffisent.
        if ((busy && sheenWanted) || time < busyUntil) drawSheen(c)
        particles.draw(c)
        drawRing(c)
    }

    /**
     * Au-dessus des prises et du voile, en coordonnées photo : collés à la photo, ils suivent le zoom et partent à l'export
     * (sans `fx` : à leur place enregistrée, sans rien du geste en cours).
     */
    private fun drawStickers(c: Canvas, p: Bitmap, m: Matrix, fx: Boolean) {
        if (stickers.isEmpty()) return
        m.getValues(values)
        val view = values[Matrix.MSCALE_X]
        val unit = StickerPainter.stickerUnit(p.width, p.height)
        val held = if (fx) drag else null
        fun one(s: Sticker, content: StickerContent, lift: Float = 1f, alpha: Float = 1f) {
            val o = if (fx) glide[s.kind] else null
            painter.draw(c, content, s, (s.x + (o?.x ?: 0f)) * p.width, (s.y + (o?.y ?: 0f)) * p.height, unit, view, stickerStyle, lift, alpha)
        }
        var saved = c.save()
        c.concat(m)
        for (s in held?.preview ?: stickers) {
            if (s.kind == held?.start?.kind) continue
            one(s, stickerContent(s.kind, stickerMeta) ?: continue)
        }
        c.restoreToCount(saved)
        if (held == null) return
        drawCorner(c, p)
        // Celui qu'on tient passe devant, un peu soulevé ; sur la corbeille il rétrécit et s'efface.
        saved = c.save()
        c.concat(m)
        one(held.current, held.content, if (!held.active) 1f else if (held.hot) LIFT * 0.6f else LIFT, if (held.hot) 0.55f else 1f)
        c.restoreToCount(saved)
    }

    /** Le rangement : une équerre au coin et le contour de la place qui attend, du même tracé que les repères. */
    private fun drawCorner(c: Canvas, p: Bitmap) {
        val d = drag ?: return
        val corner = d.corner ?: return
        val slot = d.slot ?: return
        if (!d.active || d.hot) return
        matrix.getValues(values)
        val view = values[Matrix.MSCALE_X]
        val k = view * StickerPainter.stickerUnit(p.width, p.height)
        val tx = values[Matrix.MTRANS_X]
        val ty = values[Matrix.MTRANS_Y]
        val px = if (corner.right) tx + p.width * view - BRACKET_INSET * k else tx + BRACKET_INSET * k
        val py = if (corner.bottom) ty + p.height * view - BRACKET_INSET * k else ty + BRACKET_INSET * k
        val arm = BRACKET_ARM * density
        guidePath.rewind()
        guidePath.moveTo(px + if (corner.right) -arm else arm, py)
        guidePath.lineTo(px, py)
        guidePath.lineTo(px, py + if (corner.bottom) -arm else arm)
        val size = painter.size(d.content)
        val w = size.w * d.current.scale * k
        val h = size.h * d.current.scale * k
        val r = if (d.current.kind is StickerKind.OfRule) h / 2 else StickerSpec.RADIUS * d.current.scale * k
        val x = tx + slot.first * k
        val y = ty + slot.second * k
        outline.set(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
        guidePath.addRoundRect(outline, r, r, Path.Direction.CW)
        strokeGuide(c, guidePath)
    }

    /**
     * Les repères, en coordonnées écran pour garder leur épaisseur à tout zoom : un trait clair sur un liseré sombre,
     * qui passe derrière le corps des autocollants et ne barre ainsi ni texte ni icône.
     */
    private fun drawGuides(c: Canvas) {
        val d = drag ?: return
        val p = photo ?: return
        if (d.guides.isEmpty() || cloth.unfolding) return
        matrix.getValues(values)
        val view = values[Matrix.MSCALE_X]
        val unit = StickerPainter.stickerUnit(p.width, p.height)
        val k = view * unit   // pixels écran par dp d'autocollant
        val tx = values[Matrix.MTRANS_X]
        val ty = values[Matrix.MTRANS_Y]
        fun x(v: Float) = (tx + v * k).roundToInt().toFloat()
        fun y(v: Float) = (ty + v * k).roundToInt().toFloat()
        val saved = c.save()
        c.clipRect(tx, ty, tx + p.width * view, ty + p.height * view)
        for (s in d.preview ?: stickers) {
            val shown = if (s.kind == d.current.kind) d.current else s
            val content = stickerContent(shown.kind, stickerMeta) ?: continue
            val size = painter.size(content)
            val w = size.w * shown.scale * k - GUIDE_INSET * density
            val h = size.h * shown.scale * k - GUIDE_INSET * density
            val r = if (shown.kind is StickerKind.OfRule) h / 2 else StickerSpec.RADIUS * shown.scale * k
            body.rewind()
            body.addRoundRect(-w / 2, -h / 2, w / 2, h / 2, r, r, Path.Direction.CW)
            turn.setRotate(shown.rotation)
            val o = glide[shown.kind]
            turn.postTranslate(tx + (shown.x + (o?.x ?: 0f)) * p.width * view, ty + (shown.y + (o?.y ?: 0f)) * p.height * view)
            body.transform(turn)
            c.clipOutPath(body)
        }
        guidePath.rewind()
        fun line(x0: Float, y0: Float, x1: Float, y1: Float) {
            guidePath.moveTo(x0, y0)
            guidePath.lineTo(x1, y1)
        }
        val tick = STEP_TICK * density
        for (g in d.guides) when (g) {
            is Guide.Line -> if (g.axis == 0) line(x(g.pos), y(g.from), x(g.pos), y(g.to)) else line(x(g.from), y(g.pos), x(g.to), y(g.pos))
            is Guide.Step -> if (g.axis == 0) {
                line(x(g.from), y(g.at), x(g.to), y(g.at))
                for (v in floatArrayOf(g.from, g.to)) line(x(v), y(g.at) - tick, x(v), y(g.at) + tick)
            } else {
                line(x(g.at), y(g.from), x(g.at), y(g.to))
                for (v in floatArrayOf(g.from, g.to)) line(x(g.at) - tick, y(v), x(g.at) + tick, y(v))
            }
            is Guide.Turn -> {
                val a = Math.toRadians(g.angle.toDouble())
                val dx = (cos(a) * g.half).toFloat()
                val dy = (sin(a) * g.half).toFloat()
                line(tx + (g.x - dx) * k, ty + (g.y - dy) * k, tx + (g.x + dx) * k, ty + (g.y + dy) * k)
            }
        }
        strokeGuide(c, guidePath)
        c.restoreToCount(saved)
    }

    private fun strokeGuide(c: Canvas, path: Path) {
        guideLine.color = GUIDE_EDGE
        guideLine.strokeWidth = 3 * density
        c.drawPath(path, guideLine)
        guideLine.color = Palette.SURFACE
        guideLine.strokeWidth = density
        c.drawPath(path, guideLine)
    }

    /**
     * La corbeille, tant qu'un autocollant est déplacé : un bandeau sombre qui monte du bas de la vue et une icône
     * qui ne bouge pas. Au passage de l'autocollant, seule la couleur change (et le téléphone vibre, voir dragTo).
     */
    private fun drawTrash(c: Canvas) {
        val d = drag ?: return
        if (!d.active) return
        if (d.shownAt == 0L) d.shownAt = SystemClock.uptimeMillis()
        val a = ((SystemClock.uptimeMillis() - d.shownAt) / TRASH_FADE_MS).coerceIn(0f, 1f)
        val bottom = height - overlap
        val top = bottom - TRASH_BAND * density
        trashBand.shader = LinearGradient(0f, top, 0f, bottom, 0, ((Palette.VEIL * a * 255).roundToInt() shl 24), Shader.TileMode.CLAMP)
        c.drawRect(0f, top, width.toFloat(), bottom, trashBand)
        val x = trashX()
        val y = trashY()
        val r = TRASH_SIZE / 2 * density
        trashFill.style = Paint.Style.FILL
        trashFill.color = if (d.hot) Role.FINISH.color else TRASH_REST
        trashFill.alpha = (Color.alpha(trashFill.color) * a).roundToInt()
        c.drawCircle(x, y, r, trashFill)
        val h = (12 * density).roundToInt()
        trashIcon.alpha = (255 * a).roundToInt()
        trashIcon.setBounds(x.roundToInt() - h, y.roundToInt() - h, x.roundToInt() + h, y.roundToInt() + h)
        trashIcon.draw(c)
        if (a < 1f) postInvalidateOnAnimation()
    }

    private fun drawHolds(c: Canvas, p: Bitmap, m: Matrix, unit: Float, fx: Boolean) {
        if (shapes.isEmpty()) return
        val k = if (fx) veilLevel else 1f
        // Tout est dessiné en coordonnées photo : les tracés restent identiques d'une image à l'autre
        // (cache de tracés du moteur), les largeurs en px écran sont divisées par l'échelle.
        m.getValues(values)
        val scale = values[Matrix.MSCALE_X]
        c.save()
        c.concat(m)
        if (k > 0f) {
            veil.alpha = (Fx.VEIL * k * 255).roundToInt()
            c.drawRect(0f, 0f, p.width.toFloat(), p.height.toFloat(), veil)
            for (s in shapes) c.drawPath(s.path, photoPaint)
        }
        for (s in shapes) {
            val grow = if (fx && s.path === growing) easeOut((time - growStart) / Fx.DRAW_IN_S) else 1f
            val sel = fx && s.selected && !reading   // jamais de sélection dans l'export
            fill.color = (s.color and 0xFFFFFF) or ((Fx.FILL_ALPHA * grow * k * 255).roundToInt() shl 24)
            c.drawPath(s.path, fill)
            var outline = s.path
            if (grow < 1f) {
                measure.setPath(s.path, true)
                segment.rewind()
                measure.getSegment(0f, measure.length * grow, segment, true)
                outline = segment
            }
            halo.strokeWidth = (if (sel) Fx.HALO_SEL_WIDTH else Fx.HALO_WIDTH) * unit / scale
            halo.color = if (sel) Fx.HALO_SEL_COLOR else Fx.HALO_COLOR
            c.drawPath(outline, halo)
            stroke.strokeWidth = Fx.STROKE_WIDTH * unit / scale
            stroke.color = s.color
            c.drawPath(outline, stroke)
        }
        c.restore()
    }

    /** Reflet diagonal coloré qui balaie la photo pendant l'analyse. */
    private fun drawSheen(c: Canvas) {
        val diag = hypot(rect.width(), rect.height())
        if (diag <= 0f) return
        val w = Fx.SHEEN_WIDTH * diag
        val phase = (time % Fx.SHEEN_S) / Fx.SHEEN_S
        val center = -w + phase * (diag + 2 * w)
        c.save()
        c.clipRect(rect)
        c.translate(rect.left, rect.top)
        c.rotate(Math.toDegrees(atan2(rect.height() / diag, rect.width() / diag).toDouble()).toFloat())
        c.translate(center - w / 2, 0f)
        c.scale(w, 1f)
        c.drawRect(-100f, -2 * diag, 100f, 2 * diag, sheen)
        c.restore()
    }

    /** Anneau en dégradé conique qui pulse sur le point analysé. */
    private fun drawRing(c: Canvas) {
        if (!analysing) return
        point[0] = analysisX
        point[1] = analysisY
        matrix.mapPoints(point)
        val t = time - analysisStart
        val r = Fx.RING_RADIUS * density * (1f + 0.12f * sin(t * 9f)) * easeOut(t * 1000f / Motion.FAST)
        c.save()
        c.translate(point[0], point[1])
        c.rotate(Math.toDegrees((t * 5f).toDouble()).toFloat())
        ring.strokeWidth = Fx.RING_WIDTH * 3 * density
        ring.alpha = 60
        c.drawCircle(0f, 0f, r, ring)
        ring.strokeWidth = Fx.RING_WIDTH * density
        ring.alpha = 255
        c.drawCircle(0f, 0f, r, ring)
        c.restore()
        c.drawCircle(point[0], point[1], 2.5f * density, dot)
    }

    companion object {
        const val MIN_ZOOM = 0.8f
        const val MAX_ZOOM = 12f
        private const val LIFT = 1.06f           // un autocollant tenu au doigt grossit un peu
        private const val SNAP_REACH = 6f        // dp d'écran : accroche aux repères sous le doigt, quel que soit le zoom
        private const val SNAP_SPEED = 800f      // dp/s : plus vite, rien n'accroche
        private const val BRACKET_INSET = 6f     // dp d'autocollant, du bord de la photo à l'équerre
        private const val BRACKET_ARM = 20f      // dp
        private const val GLIDE_TAU = Motion.FAST / 1000f / 3.5f   // s : la course est finie à 97 % en `Motion.FAST`
        private const val GLIDE_END = 0.3f       // dp d'autocollant
        private const val STEP_TICK = 4f         // dp
        private const val GUIDE_INSET = 3f       // dp rentrés dans le corps : un trait le long d'un bord reste entier
        private const val GUIDE_EDGE = 0x73000000
        private const val TRASH_SIZE = 48f       // dp
        private const val TRASH_BAND = 132f      // dp, hauteur du bandeau
        private const val TRASH_FADE_MS = Motion.FAST.toFloat()
        private const val TRASH_MARGIN = 16f     // dp, au-dessus du panneau
        private const val TRASH_REACH = 44f      // dp du centre de la corbeille où elle s'active
        private val TRASH_REST = (Palette.VEIL * 255).roundToInt() shl 24
    }
}
