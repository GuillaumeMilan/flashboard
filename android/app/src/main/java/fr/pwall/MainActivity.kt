package fr.pwall

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = AtomicInteger()

    // Interface : fil principal seulement.
    private lateinit var wall: WallView
    private lateinit var subtitle: TextView
    private lateinit var hintView: TextView
    private lateinit var status: TextView
    private lateinit var undoText: TextView
    private lateinit var welcome: View
    private lateinit var busyBar: BusyBar
    private lateinit var messageBar: MessageBar
    private var flash: String? = null   // message passager dans la ligne d'indication
    private val endFlash = Runnable { flash = null; hintView.text = contextHint() }
    private lateinit var measures: View
    private val chips = LinkedHashMap<Role, View>()
    private var selectedRole: Role? = null
    private var uiContours: List<Contour> = emptyList()
    private var uiSelected: Contour? = null
    private var merging = false
    private var meta = BlocMeta()   // nom, cotation, règles du bloc en cours
    private var stickers: List<Sticker> = emptyList()   // où elles figurent sur la photo ; `meta` dit ce qu'elles montrent
    private var stickerStyle = 0   // commun à tous les autocollants du bloc
    private val stickerPainter by lazy { StickerPainter(this) }
    private val sheets by lazy { StickerSheets(this, stickerHost) }
    private lateinit var stickerPill: View
    private var reading = false
    private lateinit var actions: View
    private lateinit var altPill: View
    private lateinit var mergePill: View
    private lateinit var clearPill: View
    private lateinit var zoomBox: CheckBox
    private lateinit var quantBox: CheckBox
    private lateinit var nnapiBox: CheckBox
    private var photo: Bitmap? = null
    private var brush = Role.HAND
    private val lines = ArrayDeque<String>()

    // État du fil de travail : jamais touché ailleurs.
    private var sam: Sam? = null
    private var full: Region? = null
    private val windows = ArrayList<Region>()
    private val holds = ArrayList<Hold>()
    private var selected: Hold? = null
    private var modelQuantized = true
    private var modelNnapi = false

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) openUri(photoUri())
    }
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) openUri(uri)
    }
    private val pickBloc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openBloc(uri)
    }
    private val pickSource = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        // Sans URI en retour, c'est l'appareil photo : il a écrit dans notre fichier.
        val uri = result.data?.data
        if (uri != null) openAny(uri) else openUri(photoUri())
    }
    private val saveBlocTo = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) saveBloc(uri)
    }
    private val saveImageTo = registerForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        if (uri != null) saveImage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.BG
        window.navigationBarColor = Palette.BG
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        wall = WallView(this).apply {
            onTap = ::touch
            onStickerTap = { cycleStickerStyle() }
            onStickerLongPress = ::editSticker
            onStickersChange = ::setStickers
            onStickerTrash = ::trashSticker
        }
        welcome = welcomeScreen()
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            addView(editorScreen(), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(welcome, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            messageBar = MessageBar(context)
            // La couche prend les marges du système ; la barre garde les siennes.
            addView(FrameLayout(context).apply {
                fitsSystemWindows = true
                addView(messageBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(Dim.S4), dp(Dim.S4), dp(Dim.S4), dp(Dim.S4)) })
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        })
        styleChips()
        styleActions()
        onBackPressedDispatcher.addCallback(this, backToWelcome)
        reloadModel()
        if (savedInstanceState == null) openIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openIntent(intent)
    }

    /** Un .fb ouvert depuis un gestionnaire de fichiers, ou partagé vers Flashboard depuis une messagerie. */
    private fun openIntent(intent: Intent) {
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) openBloc(uri)
    }

    private fun params(w: Int, h: Int, weight: Float = 0f, start: Int = 0, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { marginStart = start; topMargin = top }

    private fun row(vararg views: View) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            for (v in views) addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        })
    }

    private fun iconButton(res: Int, description: String, action: (View) -> Unit) = ImageButton(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Palette.TEXT)
        contentDescription = description
        background = pressLayer(oval = true)
        setOnClickListener { action(it) }
    }

    private fun editorScreen() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        fitsSystemWindows = true
        addView(topBar(), params(MATCH_PARENT, dp(56)))
        busyBar = BusyBar(context)
        addView(busyBar, params(MATCH_PARENT, dp(2)))
        addView(wall, params(MATCH_PARENT, 0, 1f))
        addView(panel(), params(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -dp(Fx.OVERLAP_DP.toInt()) })
    }

    private fun topBar() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Dim.S2), 0, dp(Dim.S1), 0)
        val title = label("Flashboard", Type.TITLE, Palette.TEXT, bold = true).apply { letterSpacing = -0.01f; gradientText() }
        subtitle = label(NO_HOLD, Type.CAPTION, Palette.MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        // Le titre ramène à l'accueil.
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(Dim.S2), dp(Dim.S1), dp(Dim.S2), dp(Dim.S1))
            background = ripple(shape(Color.TRANSPARENT, dpf(Dim.R_S)), dpf(Dim.R_S))
            contentDescription = "Revenir à l'accueil"
            addView(title)
            addView(subtitle)
            setOnClickListener { leave() }
        }, params(WRAP_CONTENT, WRAP_CONTENT))
        addView(View(context), params(0, 0, 1f))
        // Un bouton par intention : faire entrer, garder, envoyer.
        val side = dp(Dim.CONTROL)
        addView(iconButton(R.drawable.ic_open, "Ouvrir") { chooseSource() }, params(side, side))
        addView(iconButton(R.drawable.ic_save, "Enregistrer") { save(it) }, params(side, side))
        addView(iconButton(R.drawable.ic_share, "Partager") { share(it) }, params(side, side))
        // Outils de mise au point : absents de la version release.
        if (BuildConfig.DEBUG) addView(iconButton(R.drawable.ic_more, "Mesures") { measures.visibility = if (measures.visibility == View.VISIBLE) View.GONE else View.VISIBLE }, params(side, side))
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = topSurface()
        setPadding(dp(Dim.S4), dp(Dim.STROKE_LINE), dp(Dim.S4), dp(Dim.S4))
        // Hauteur fixe où tiennent deux lignes : un message long ne doit pas déplacer la photo.
        hintView = label(IDLE_HINT, Type.LABEL, Palette.MUTED).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(hintView, params(MATCH_PARENT, dp(Dim.CONTROL)))
        addView(chipRow(), params(MATCH_PARENT, dp(Dim.CONTROL)))
        addView(actionRow(), params(MATCH_PARENT, dp(Dim.CONTROL), top = dp(Dim.S2)))
        addView(measuresPanel(), params(MATCH_PARENT, WRAP_CONTENT, top = dp(Dim.S2)))
    }

    private fun chipRow() = LinearLayout(this).apply {
        for ((i, role) in Role.values().withIndex()) {
            val chip = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                clipChildren = false
                addView(dot(role, 10f))
                addView(label(role.label, Type.LABEL, Palette.TEXT).apply { setSingleLine() })
                setOnClickListener { chooseRole(role) }
            }
            chips[role] = chip
            addView(chip, params(0, MATCH_PARENT, 1f, start = if (i > 0) dp(Dim.S2) else 0))
        }
    }

    /** Pastille d'un rôle, de cœur `core` dp ; la vue englobe le halo. */
    private fun dot(role: Role, core: Float) = View(this).apply {
        background = DotDrawable(role.color)
        val side = dp((core * DotDrawable.HALO).roundToInt())
        layoutParams = LinearLayout.LayoutParams(side, side).apply { gravity = Gravity.CENTER_VERTICAL }
    }

    private fun styleChips() {
        val on = if (reading) null else selectedRole ?: brush
        for ((role, chip) in chips) chip.background = choice(role == on, dpf(Dim.CONTROL / 2f), role.color)
    }

    private fun actionRow() = LinearLayout(this).apply {
        actions = this
        fun action(text: String, icon: Int, run: () -> Unit) = pill(text, icon, bold = false, pad = Dim.S2, action = run)
        fun place(button: View, weight: Float = 1f) = addView(button, params(0, MATCH_PARENT, weight, start = if (childCount > 0) dp(Dim.S2) else 0))
        val undo = action("Annuler", R.drawable.ic_undo) { undo() }
        undoText = undo.getChildAt(1) as TextView
        place(undo)
        altPill = action("Autre contour", 0) { otherContour() }
        place(altPill, 1.25f)   // le libellé le plus long de la rangée
        mergePill = action("Fusionner", 0) { setMerging(!merging) }
        place(mergePill)
        clearPill = action("Effacer", R.drawable.ic_delete) { confirmClear() }
        place(clearPill)
        stickerPill = action("Autocollants", R.drawable.ic_sticker) { sheets.tray() }
        place(stickerPill, 1.4f)
    }

    /** Sans sélection : Annuler, Effacer et Autocollants. Avec une prise sélectionnée : Retirer, Autre contour et Fusionner. */
    private fun styleActions() {
        val sel = uiSelected != null
        actions.visibility = if (reading) View.INVISIBLE else View.VISIBLE   // invisible : la hauteur du panneau ne bouge pas
        undoText.text = if (sel) "Retirer" else "Annuler"
        altPill.visibility = if (sel) View.VISIBLE else View.GONE
        mergePill.visibility = if (sel) View.VISIBLE else View.GONE
        clearPill.visibility = if (sel) View.GONE else View.VISIBLE
        stickerPill.visibility = if (sel) View.GONE else View.VISIBLE
        if (!sel) merging = false
        mergePill.background = choice(merging, dpf(Dim.CONTROL / 2f))
    }

    /** Mode fusion : le prochain toucher est réuni à la prise sélectionnée. */
    private fun setMerging(on: Boolean) {
        merging = on && uiSelected != null
        styleActions()
        if (merging || uiSelected != null) setHint(contextHint())
    }

    private fun measuresPanel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        background = shape(Palette.RAISED, dpf(Dim.R_M))
        setPadding(dp(Dim.S3), dp(Dim.S2), dp(Dim.S3), dp(Dim.S2))
        val tint = ColorStateList.valueOf(Palette.ACCENT)
        fun box(text: String, checked: Boolean) = CheckBox(context).apply {
            this.text = text; isChecked = checked; buttonTintList = tint; setTextColor(Palette.TEXT)
        }
        zoomBox = box("Zoom", true)
        quantBox = box("Quantifié", true).apply { setOnClickListener { reloadModel() } }
        nnapiBox = box("NNAPI", false).apply { setOnClickListener { reloadModel() } }
        val grid = pill("Grille") { encodeGrid() }.apply {
            val r = dpf(Dim.CONTROL / 2f)
            background = ripple(shape(Palette.SURFACE, r), r)
        }
        addView(row(zoomBox, quantBox, nnapiBox, grid))
        status = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            textSize = Type.CAPTION
            setTextColor(Palette.MUTED)
            setLines(6)
        }
        addView(status, params(MATCH_PARENT, WRAP_CONTENT, top = dp(Dim.S2)))
        measures = this
    }

    private fun welcomeScreen() = FrameLayout(this).apply {
        isClickable = true
        setBackgroundColor(Palette.BG)  // opaque : l'éditeur dessous ne doit pas transparaître
        addView(OrbsView(context), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            fitsSystemWindows = true
            clipChildren = false      // la lueur du bouton et des pastilles déborde de leurs limites
            clipToPadding = false
            setPadding(dp(Dim.S8), 0, dp(Dim.S8), 0)
            addView(label("Flashboard", Type.DISPLAY, Palette.TEXT, bold = true).apply { letterSpacing = -0.03f; gradientText() })
            addView(label("Photographiez un mur, touchez les prises, composez votre bloc.", Type.BODY, Palette.MUTED).apply {
                gravity = Gravity.CENTER
                maxWidth = dp(270)
            }, params(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins(0, dp(Dim.S3), 0, dp(Dim.S8)) })
            fun large(text: String, icon: Int = 0, primary: Boolean = false, action: () -> Unit) =
                pill(text, icon, primary, Dim.CONTROL_L, Type.BODY, action = action)
            val primary = large("Prendre une photo", R.drawable.ic_camera, primary = true) { shoot() }
            // La lueur est une vue plus grande, glissée sous le bouton par des marges négatives.
            val glow = dp(Dim.S6)
            val drop = dp(Dim.S2)
            addView(FrameLayout(context).apply {
                background = GlowDrawable(Palette.G2, glow.toFloat(), drop.toFloat(), dpf(Dim.CONTROL_L / 2f))
                setPadding(glow, glow, glow, glow + drop)
                addView(primary, FrameLayout.LayoutParams(MATCH_PARENT, dp(Dim.CONTROL_L)))
            }, params(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(-glow, -glow, -glow, -glow - drop) })
            addView(large("Choisir dans la galerie") { pickImage.launch("image/*") }, params(MATCH_PARENT, dp(Dim.CONTROL_L), top = dp(Dim.S3)))
            addView(large("Ouvrir un bloc (.fb)") { pickBloc.launch(arrayOf("*/*")) }, params(MATCH_PARENT, dp(Dim.CONTROL_L), top = dp(Dim.S3)))
            addView(LinearLayout(context).apply {
                clipChildren = false
                setPadding(0, dp(Dim.S2), 0, dp(Dim.S2))
                for ((i, role) in Role.values().withIndex()) {
                    addView(dot(role, 8f).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = if (i > 0) dp(Dim.S2) else 0 })
                    addView(label(role.label, Type.CAPTION, Palette.MUTED))
                }
            }, params(WRAP_CONTENT, WRAP_CONTENT, top = dp(Dim.S4)))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private val backToWelcome = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = leave()
    }

    /** Retour à l'accueil, après confirmation si un bloc est en cours. */
    private fun leave() {
        if (uiContours.isEmpty() && meta.isEmpty) return showWelcome()
        confirm(
            "Quitter ce bloc ?", "Les prises choisies seront perdues.",
            DialogAction("Enregistrer", Palette.ACCENT_TEXT) { saveBlocTo.launch(blocName()) },
            DialogAction("Quitter", Palette.DANGER) { showWelcome() },
            DialogAction("Rester"),
        )
    }

    private fun showWelcome() {
        welcome.visibility = View.VISIBLE
        backToWelcome.isEnabled = false
        photo = null
        uiContours = emptyList()
        uiSelected = null
        selectedRole = null
        meta = BlocMeta()
        stickerStyle = 0
        sheets.dismiss()
        setStickers(emptyList())
        merging = false
        reading = false
        wall.setReading(false, animate = false)
        wall.clear()
        showBusy(false)
        setHint(IDLE_HINT)
        styleChips()
        styleActions()
        subtitle.text = NO_HOLD
        submit(quick = true) {
            windows.clear()
            full = null
            holds.clear()
            selected = null
            refresh()   // une analyse encore en cours a pu rendre son résultat après la remise à zéro
        }
    }

    private fun log(line: String) = runOnUiThread {
        lines.addLast(line)
        while (lines.size > 6) lines.removeFirst()
        status.text = lines.joinToString("\n")
    }

    private fun hint(text: String) = runOnUiThread { setHint(text) }

    private fun setHint(text: String) {
        flash = null
        hintView.removeCallbacks(endFlash)
        hintView.text = text
    }

    /** Ce que la ligne d'indication dit quand rien de particulier ne se passe. */
    private fun contextHint() = when {
        merging -> MERGE_HINT
        reading -> READING_HINT
        uiSelected != null -> SELECTED_HINT
        stickers.isNotEmpty() -> STICKER_HINT
        else -> IDLE_HINT
    }

    /** Un message à l'utilisateur : dans la ligne d'indication en édition, dans la barre sur l'accueil (le panneau y est masqué). */
    private fun notify(text: String) = runOnUiThread {
        if (welcome.visibility == View.VISIBLE) return@runOnUiThread messageBar.show(text)
        setHint(text)
        flash = text
        hintView.postDelayed(endFlash, Motion.MESSAGE)
    }

    private fun showBusy(on: Boolean) {
        wall.setBusy(on)
        busyBar.setActive(on)
    }

    /** Lance une tâche sur le fil de travail, depuis le fil principal ; `quick` : pas d'état occupé. */
    private fun submit(quick: Boolean = false, job: () -> Unit) {
        if (worker.isShutdown) return
        if (!quick && pending.getAndIncrement() == 0) showBusy(true)
        try {
            worker.execute {
                try {
                    job()
                } catch (e: Throwable) {
                    log("Erreur : ${e.message}")
                    refresh()   // l'indication d'une analyse interrompue ne doit pas rester
                    notify("Une erreur est survenue" + (e.message?.let { " : $it" } ?: ""))
                } finally {
                    if (!quick && pending.decrementAndGet() == 0) runOnUiThread { if (pending.get() == 0) showBusy(false) }
                }
            }
        } catch (e: RejectedExecutionException) {   // fermeture entre le test et l'envoi
            if (!quick) pending.decrementAndGet()
        }
    }

    private fun reloadModel() {
        // Le release n'embarque que les modèles quantifiés ; les cases du panneau de mesures n'existent qu'en debug.
        val quantized = !BuildConfig.DEBUG || quantBox.isChecked
        val nnapi = BuildConfig.DEBUG && nnapiBox.isChecked
        submit {
            loadModel(quantized, nnapi)
            windows.clear()
            full = null
        }
    }

    /** Sur le fil de travail : charge le modèle (se souvient des choix pour un second essai) ; faux s'il n'a pas pu l'être. */
    private fun loadModel(quantized: Boolean, nnapi: Boolean): Boolean {
        modelQuantized = quantized
        modelNnapi = nnapi
        return try {
            sam?.close()
            sam = null
            val t = SystemClock.elapsedRealtime()
            sam = Sam(this, quantized, nnapi, THREADS)
            log("Modèle ${if (quantized) "quantifié" else "complet"}${if (nnapi) " NNAPI" else ""} chargé : ${SystemClock.elapsedRealtime() - t} ms")
            true
        } catch (e: Exception) {
            log("Chargement du modèle impossible : ${e.message}")
            false
        }
    }

    private fun shoot() {
        try {
            takePhoto.launch(photoUri())
        } catch (e: ActivityNotFoundException) {
            notify("Aucune application photo disponible")
        }
    }

    /**
     * « Ouvrir » : la fenêtre d'Android, avec l'appareil photo, la galerie et les fichiers.
     * Un fichier choisi est une photo ou un bloc .fb ; `openAny` les distingue au contenu.
     */
    private fun chooseSource() {
        val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", BLOC_MIME, "application/octet-stream", "application/zip"))
        }
        val out = photoUri()
        val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, out)
            clipData = ClipData.newRawUri("", out)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // Une ancienne photo ne doit pas passer pour la nouvelle si le retour ne porte pas d'URI.
        File(File(cacheDir, "photos"), "mur.jpg").delete()
        try {
            pickSource.launch(Intent.createChooser(pick, "Ouvrir").putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera)))
        } catch (e: ActivityNotFoundException) {
            notify("Aucune application pour ouvrir une photo")
        }
    }

    /** Une photo si le fichier se décode comme une image, sinon un bloc .fb. */
    private fun openAny(uri: Uri) = submit(quick = true) {
        val image = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            bounds.outWidth > 0
        } catch (e: Exception) {
            false
        }
        runOnUiThread { if (!isDestroyed) { if (image) openUri(uri) else openBloc(uri) } }
    }

    /** Le fichier où l'appareil photo écrit : toujours le même, pour le retrouver si l'activité est recréée entre-temps. */
    private fun photoUri(): Uri {
        val dir = File(cacheDir, "photos").apply { mkdirs() }
        return FileProvider.getUriForFile(this, "$packageName.files", File(dir, "mur.jpg"))
    }

    private fun openUri(uri: Uri) = submit {
        try {
            val bmp = decode(uri) ?: return@submit
            runOnUiThread { if (!isDestroyed) setPhoto(bmp) }
        } catch (e: Exception) {
            log("Image illisible : ${e.message}")
            notify("Image illisible")
        } catch (e: OutOfMemoryError) {
            notify("Image trop lourde")
        }
    }

    /** Sur le fil de travail : la photo décodée, redressée et ramenée à MAX_SIDE ; null (avec un message) si elle est illisible. */
    private fun decode(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val opts = BitmapFactory.Options()
        // Puissance de deux la plus grande qui garde le plus grand côté décodé au moins à MAX_SIDE.
        opts.inSampleSize = Integer.highestOneBit(max(1, max(bounds.outWidth, bounds.outHeight) / BlocFile.MAX_SIDE))
        var bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (bmp == null) {
            log("Image illisible")
            notify("Image illisible")
            return null
        }
        val turn = contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val s = min(1f, BlocFile.MAX_SIDE.toFloat() / max(bmp.width, bmp.height))
        if (turn != 0f || s < 1f) {
            val m = Matrix().apply { postScale(s, s); postRotate(turn) }
            val scaled = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        return bmp
    }

    private fun setPhoto(bmp: Bitmap) {
        photo = bmp
        welcome.visibility = View.GONE
        backToWelcome.isEnabled = true
        wall.setPhoto(bmp)
        wall.show(emptyList())
        uiContours = emptyList()
        uiSelected = null
        selectedRole = null
        meta = BlocMeta()
        stickerStyle = 0
        sheets.dismiss()
        setStickers(emptyList())
        reading = false
        wall.setReading(false, animate = false)
        styleChips()
        styleActions()
        subtitle.text = NO_HOLD
        setHint(IDLE_HINT)
        messageBar.hide()
        log("Photo ${bmp.width} × ${bmp.height} px")
        submit {
            windows.clear()
            full = null
            holds.clear()
            selected = null
            refresh()   // une analyse de l'ancienne photo a pu rendre son contour après la remise à zéro
        }
    }

    private fun windowSide(bmp: Bitmap) = (WINDOW_FRACTION * min(bmp.width, bmp.height)).roundToInt()

    /** Une fenêtre convient si le point est loin de ses bords, sauf des bords qui sont ceux de la photo. */
    private fun covers(r: Area, x: Float, y: Float, bmp: Bitmap): Boolean {
        val m = r.w / 4f
        val left = if (r.x0 == 0) 0f else r.x0 + m
        val top = if (r.y0 == 0) 0f else r.y0 + m
        val right = if (r.x0 + r.w == bmp.width) bmp.width.toFloat() else r.x0 + r.w - m
        val bottom = if (r.y0 + r.h == bmp.height) bmp.height.toFloat() else r.y0 + r.h - m
        return x >= left && x <= right && y >= top && y <= bottom
    }

    /** `capped` : au plus MAX_WINDOWS fenêtres gardées, la moins récemment utilisée sortant la première. */
    private fun encodeWindow(bmp: Bitmap, model: Sam, x0: Int, y0: Int, side: Int, capped: Boolean = true): Region {
        val crop = Bitmap.createBitmap(bmp, x0, y0, side, side)
        val region = Region(Area(x0, y0, side, side), model.encode(crop))
        windows.add(region)
        if (capped) while (windows.size > MAX_WINDOWS) windows.removeAt(0)
        return region
    }

    /** Sur le fil de travail : encode la photo entière, à la première demande. */
    private fun encodeFull(bmp: Bitmap, model: Sam): Region {
        val t = SystemClock.elapsedRealtime()
        val region = Region(Area(0, 0, bmp.width, bmp.height), model.encode(bmp))
        log("Encodage photo entière : ${SystemClock.elapsedRealtime() - t} ms")
        full = region
        return region
    }

    /** La prise sous le point : la plus petite, pour pouvoir viser une prise posée sur un macro. */
    private fun <T> smallestAt(items: List<T>, x: Float, y: Float, contour: (T) -> Contour): T? =
        items.filter { Outline.contains(contour(it).points, x, y) }.minByOrNull { contour(it).area }

    private fun touch(x: Float, y: Float) {
        if (reading) return
        val bmp = photo ?: return
        val zoom = zoomBox.isChecked
        val role = brush
        val merge = merging
        if (merge) setMerging(false)
        // Une détection a lieu si le point est libre, ou sur la prise déjà sélectionnée (pour chercher une prise posée dessus).
        val hit = smallestAt(uiContours, x, y) { it }
        val detects = hit == null || hit === uiSelected
        if (detects) {
            wall.analysing(x, y)
            setHint("Analyse…")
        }
        submit(quick = !detects) {
            try {
                if (merge) mergeTap(bmp, x, y, zoom) else tap(bmp, x, y, zoom, role)
            } finally {
                runOnUiThread { wall.clearAnalysing() }
            }
        }
    }

    private class Found(val region: Region, val masks: Masks, val index: Int, val contour: Contour, val ms: Long)

    /** Sur le fil de travail : le contour au point (x, y), ou null (avec un message) s'il n'y en a pas. */
    private fun detect(bmp: Bitmap, x: Float, y: Float, zoom: Boolean): Found? {
        // reloadModel passe toujours avant un toucher : sans modèle, son chargement a échoué ; un second essai.
        val model = sam ?: run { loadModel(modelQuantized, modelNnapi); sam } ?: run {
            refresh()
            notify("Le modèle de détection n'a pas pu se charger")
            return null
        }
        val t0 = SystemClock.elapsedRealtime()
        var encodeMs = 0L
        fun obtain(): Region = if (zoom) {
            // La fenêtre trouvée redevient la plus récente.
            windows.firstOrNull { covers(it.area, x, y, bmp) }?.also { windows.remove(it); windows.add(it) } ?: run {
                val side = windowSide(bmp)
                val x0 = (x - side / 2f).roundToInt().coerceIn(0, bmp.width - side)
                val y0 = (y - side / 2f).roundToInt().coerceIn(0, bmp.height - side)
                encodeWindow(bmp, model, x0, y0, side).also { encodeMs = SystemClock.elapsedRealtime() - t0 }
            }
        } else {
            full ?: encodeFull(bmp, model)
        }
        val region = try {
            obtain()
        } catch (e: OutOfMemoryError) {
            // Les prises ne retiennent plus d'embeddings : vider le cache libère vraiment la mémoire.
            windows.clear()
            full = null
            try {
                obtain()
            } catch (e: OutOfMemoryError) {
                refresh()
                notify("Mémoire insuffisante pour analyser cette zone")
                return null
            }
        }
        val t1 = SystemClock.elapsedRealtime()
        val masks = model.decode(region.emb, x - region.area.x0, y - region.area.y0)
        val decodeMs = SystemClock.elapsedRealtime() - t1
        val first = masks.defaultIndex()
        val found = (0..2).map { (first + it) % 3 }.firstNotNullOfOrNull { i -> contour(masks, region.area, i)?.let { i to it } }
        if (found == null) {
            refresh()
            hint("Aucun contour trouvé ici")
            return null
        }
        val total = SystemClock.elapsedRealtime() - t0
        val how = when {
            !zoom -> "photo entière"
            encodeMs > 0 -> "zoom, encodage $encodeMs ms"
            else -> "zoom, fenêtre en cache"
        }
        log("Toucher : $total ms ($how, décodage $decodeMs ms)")
        return Found(region, masks, found.first, found.second, total)
    }

    private fun tap(bmp: Bitmap, x: Float, y: Float, zoom: Boolean, role: Role) {
        val hit = smallestAt(holds, x, y) { it.contour }
        if (hit != null && hit !== selected) {
            selected = hit
            refresh()
            return
        }
        val found = detect(bmp, x, y, zoom)
        // La même prise, avec le contour d'aujourd'hui ou celui de la première détection.
        fun same(h: Hold, c: Contour) = c.overlap(h.contour) > DUPLICATE || c.overlap(h.origin) > DUPLICATE
        // Toucher la prise sélectionnée : une prise posée dessus s'ajoute ; sinon (même contour, ou rien) on la désélectionne.
        if (hit != null && (found == null || same(hit, found.contour))) {
            selected = null
            refresh()
            return
        }
        if (found == null) return
        // Point juste hors du polygone d'une prise déjà posée : on la sélectionne au lieu de la doubler.
        val twin = if (hit == null) holds.firstOrNull { same(it, found.contour) } else null
        if (twin != null) {
            selected = twin
            refresh()
            return
        }
        selected = null
        holds.add(Hold(found.region.area, found.masks, found.index, role, found.contour, found.contour))
        refresh()
        runOnUiThread { wall.burst(found.contour.path, role.color) }
        hint("Contour en ${found.ms} ms · touchez la prise pour la corriger")
    }

    /** Réunit à la prise sélectionnée la prise touchée, ou à défaut ce qui est détecté au point touché. */
    private fun mergeTap(bmp: Bitmap, x: Float, y: Float, zoom: Boolean) {
        val base = selected ?: return refresh()
        val other = smallestAt(holds.filter { it !== base }, x, y) { it.contour }
        val extra = other?.contour ?: detect(bmp, x, y, zoom)?.contour ?: return   // detect a déjà rafraîchi et expliqué
        val merged = union(base.contour, extra)
        if (merged == null) {
            refresh()
            hint("Prises trop éloignées pour être fusionnées")
            return
        }
        if (other != null) holds.remove(other)
        base.contour = merged
        base.masks = null
        base.area = null
        refresh()
        runOnUiThread { wall.burst(merged.path, base.role.color) }
        hint("Prises fusionnées")
    }

    /** Un seul contour pour deux : les deux tracés peints sur une grille, l'interstice comblé, puis le bord retracé. */
    private fun union(a: Contour, b: Contour): Contour? {
        val box = RectF(a.box).apply { union(b.box) }
        val pad = 0.08f * max(box.width(), box.height())
        box.inset(-pad, -pad)
        val s = min(1f, MAX_CONTOUR_SIDE / max(box.width(), box.height()))
        val w = max(2, (box.width() * s).roundToInt())
        val h = max(2, (box.height() * s).roundToInt())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(w / box.width(), h / box.height())
        canvas.translate(-box.left, -box.top)
        val paint = Paint().apply { color = Color.WHITE }
        canvas.drawPath(a.path, paint)
        canvas.drawPath(b.path, paint)
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val inside = BooleanArray(w * h) { px[it] ushr 24 > 127 }
        val gap = max(1, (MERGE_GAP * max(w, h)).roundToInt())
        val closed = Outline.close(inside, w, h, gap)
        if (Outline.pieces(closed, w, h) != 1) return null   // trop éloignées : trace() ne garderait que la plus grande
        val pts = Outline.trace(closed, w, h) ?: return null
        for (i in 0 until pts.size / 2) {
            pts[2 * i] = box.left + pts[2 * i] / w * box.width()
            pts[2 * i + 1] = box.top + pts[2 * i + 1] / h * box.height()
        }
        return Contour(pts, splinePath(pts))
    }

    private fun encodeGrid() {
        val bmp = photo ?: return
        submit {
            val model = sam ?: return@submit
            val side = windowSide(bmp)
            val xs = starts(bmp.width, side)
            val ys = starts(bmp.height, side)
            windows.clear()
            log("Grille : ${xs.size * ys.size} fenêtres de $side px…")
            val t = SystemClock.elapsedRealtime()
            try {
                // Hors plafond : la mesure doit porter sur toute la grille.
                for (y0 in ys) for (x0 in xs) encodeWindow(bmp, model, x0, y0, side, capped = false)
                val ms = SystemClock.elapsedRealtime() - t
                log("Grille encodée : $ms ms (${ms / windows.size} ms par fenêtre)")
            } catch (e: Throwable) {
                log("Grille interrompue : ${e.message}")
            }
        }
    }

    /** Origines des fenêtres le long d'un axe, espacées d'une demi-fenêtre, la dernière collée au bord. */
    private fun starts(length: Int, side: Int): List<Int> {
        if (length <= side) return listOf(0)
        val n = ceil((length - side) / (side / 2f)).toInt()
        return (0..n).map { min(it * side / 2, length - side) }.distinct()
    }

    /** Lecture : plus d'édition, la photo se parcourt sans voile. Un rôle touché reprend l'édition. */
    private fun setReading(on: Boolean) {
        reading = on
        wall.setReading(on)
        if (on) {
            setMerging(false)
            uiSelected = null
            selectedRole = null
            setHint(READING_HINT)
            // Après les tâches en cours, qui pourraient encore sélectionner ou changer le message.
            submit(quick = true) {
                selected = null
                refresh()
            }
        } else {
            setHint(contextHint())
        }
        styleChips()
        styleActions()
    }

    private fun chooseRole(role: Role) {
        if (reading) setReading(false)
        else if (uiSelected == null && role == brush) return setReading(true)
        brush = role
        if (selectedRole != null) selectedRole = role
        styleChips()
        submit(quick = true) {
            selected?.let {
                it.role = role
                refresh()
            }
        }
    }

    /** « Retirer » vise la prise vue sélectionnée au toucher : une analyse en cours a pu changer `selected` depuis. */
    private fun undo() {
        val target = uiSelected
        submit(quick = true) {
            if (target != null) {
                val h = holds.firstOrNull { it.contour === target }
                if (h != null) {
                    holds.remove(h)
                    if (selected === h) selected = null
                }
            } else if (holds.isNotEmpty()) {
                holds.removeAt(holds.size - 1)
            }
            refresh()
        }
    }

    private fun otherContour() {
        val target = uiSelected ?: return
        submit {
            val h = holds.firstOrNull { it.contour === target } ?: return@submit refresh()
            val masks = h.masks
            val area = h.area
            if (masks == null || area == null) {
                refresh()
                hint("Prise fusionnée : pas d'autre contour à proposer")
                return@submit
            }
            for (step in 1..2) {
                val i = (h.index + step) % 3
                val c = contour(masks, area, i) ?: continue
                h.index = i
                h.contour = c
                log("Masque ${i + 1}/3 (score ${"%.2f".format(masks.scores[i])})")
                refresh()
                runOnUiThread { wall.burst(c.path, h.role.color) }
                return@submit
            }
            refresh()
        }
    }

    private fun confirmClear() {
        confirm(
            "Tout effacer ?", "Toutes les prises du bloc seront retirées.",
            DialogAction("Annuler"),
            DialogAction("Effacer", Palette.DANGER) {
                submit(quick = true) {
                    holds.clear()
                    selected = null
                    refresh()
                }
            },
        )
    }

    private fun share(anchor: View) = actionMenu(anchor, listOf(
        MenuAction(R.drawable.ic_image, "Une image", "Pour montrer le bloc") { shareImage() },
        MenuAction(R.drawable.ic_bloc, "Le bloc (.fb)", "Pour qu'un autre le modifie") { shareBloc() },
    ))

    private fun save(anchor: View) = actionMenu(anchor, listOf(
        MenuAction(R.drawable.ic_bloc, "Le bloc (.fb)", "Pour le rouvrir et le modifier") { saveBlocTo.launch(blocName()) },
        MenuAction(R.drawable.ic_image, "Une image", "Dans la galerie du téléphone") { saveImage(null) },
    ))

    private fun blocName() = "bloc-${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE)}.fb"

    /** Sur le fil de travail : le bloc au format .fb, la photo propre et les contours. */
    private fun writeBloc(bmp: Bitmap, meta: BlocMeta, stickers: List<Sticker>, style: Int, out: OutputStream) {
        val jpeg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        BlocFile.write(out, jpeg, bmp.width, bmp.height, holds.map { BlocFile.Entry(it.role, it.contour.points) }, meta, stickers, style)
    }

    /** Le .fb partagé : un autre téléphone peut rouvrir et modifier le bloc. */
    private fun shareBloc() {
        val bmp = photo ?: return hint("Ajoutez une photo avant de partager")
        val saved = meta
        val placed = stickers
        val style = stickerStyle
        submit {
            val file = File(File(cacheDir, "photos").apply { mkdirs() }, "bloc.fb")
            file.outputStream().use { writeBloc(bmp, saved, placed, style, it) }
            send(file, BLOC_MIME)
        }
    }

    /** Le .fb enregistré là où l'utilisateur l'a choisi : c'est la sauvegarde du bloc en cours. */
    private fun saveBloc(uri: Uri) {
        val bmp = photo ?: return hint("Ajoutez une photo avant d'enregistrer")
        val saved = meta
        val placed = stickers
        val style = stickerStyle
        submit {
            try {
                (contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException()).use { writeBloc(bmp, saved, placed, style, it) }
                notify("Bloc enregistré")
            } catch (e: Exception) {
                notify("Enregistrement impossible")
            }
        }
    }

    /** L'image du bloc : dans la galerie, ou dans `uri` quand Android demande de choisir l'emplacement (avant la version 10). */
    private fun saveImage(uri: Uri?) {
        if (uri == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            if (photo == null) return hint("Ajoutez une photo avant d'enregistrer")
            return saveImageTo.launch(imageName())
        }
        val shot = snapshot("enregistrée") ?: return
        submit {
            var target = uri
            try {
                if (target == null) {
                    target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, imageName())
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Flashboard")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }) ?: throw java.io.IOException()
                }
                (contentResolver.openOutputStream(target) ?: throw java.io.IOException()).use { shot.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                if (uri == null) contentResolver.update(target, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                notify(if (uri == null) "Image enregistrée dans la galerie" else "Image enregistrée")
            } catch (e: Exception) {
                if (uri == null && target != null) runCatching { contentResolver.delete(target, null, null) }
                notify("Enregistrement impossible")
            } finally {
                shot.recycle()
            }
        }
    }

    private fun imageName() = "flashboard-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"))}.jpg"

    /** L'image du bloc telle qu'on l'exporte, ou null avec un message ; `done` : « partagée » ou « enregistrée ». */
    private fun snapshot(done: String): Bitmap? {
        try {
            wall.snapshot()?.let { return it }
            hint("Ajoutez une photo d'abord")
        } catch (e: OutOfMemoryError) {
            notify("Image trop lourde pour être $done")
        }
        return null
    }

    /** Ouvre un .fb ; si le fichier n'est pas valide, on reste où l'on est. */
    private fun openBloc(uri: Uri) = submit {
        try {
            val content = contentResolver.openInputStream(uri)?.use { BlocFile.read(it) } ?: throw BlocFile.Invalid("Fichier illisible")
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(content.photo, 0, content.photo.size, opts)
            if (opts.outWidth != content.width || opts.outHeight != content.height) {
                throw BlocFile.Invalid("Ce fichier n'est pas un bloc Flashboard")
            }
            // Une photo plus grande que le côté de travail est réduite, et les contours avec elle.
            val side = max(content.width, content.height)
            val sample = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(max(1, side / BlocFile.MAX_SIDE)) }
            var bmp = BitmapFactory.decodeByteArray(content.photo, 0, content.photo.size, sample) ?: throw BlocFile.Invalid("Ce fichier n'est pas un bloc Flashboard")
            if (max(bmp.width, bmp.height) > BlocFile.MAX_SIDE) {
                val s = BlocFile.MAX_SIDE.toFloat() / max(bmp.width, bmp.height)
                val small = Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * s).roundToInt()), max(1, (bmp.height * s).roundToInt()), true)
                if (small !== bmp) bmp.recycle()
                bmp = small
            }
            val f = bmp.width.toFloat() / content.width
            // setPhoto vide les prises sur le fil de travail : les nôtres sont soumises après.
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                setPhoto(bmp)
                meta = content.meta
                stickerStyle = content.stickerStyle
                // Le rangement n'est pas dans le fichier : il se relit sur les positions.
                setStickers(stickerPainter.layout(meta, bmp.width, bmp.height).deduce(content.stickers))
                submit {
                    for (e in content.holds) {
                        val pts = BlocFile.scaled(e.points, f)
                        val c = Contour(pts, splinePath(pts))
                        holds.add(Hold(null, null, 0, e.role, c, c))
                    }
                    refresh()
                }
            }
        } catch (e: BlocFile.Invalid) {
            notify(e.message ?: "Ce fichier n'est pas un bloc Flashboard")
        } catch (e: OutOfMemoryError) {
            notify("Image trop lourde")
        } catch (e: Exception) {
            notify("Ce fichier n'est pas un bloc Flashboard")
        }
    }

    private fun shareImage() {
        val shot = snapshot("partagée") ?: return
        submit {
            val file = File(File(cacheDir, "photos").apply { mkdirs() }, "bloc.jpg")
            file.outputStream().use { shot.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            shot.recycle()
            send(file, "image/jpeg")
        }
    }

    private fun send(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runOnUiThread {
            try {
                startActivity(Intent.createChooser(send, "Partager le bloc").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: ActivityNotFoundException) {
                notify("Aucune application de partage")
            }
        }
    }

    /**
     * Sur le fil de travail : envoie à l'interface un instantané immuable du bloc, avec l'indication qui en découle.
     * Un message particulier (résultat, erreur) se poste après, pour passer le dernier.
     */
    private fun refresh() {
        val shapes = holds.map { Shape(it.contour.path, it.role.color, it === selected) }
        val summary = summary()
        val contours = holds.map { it.contour }
        val chosen = selected?.contour
        val role = selected?.role
        runOnUiThread {
            wall.show(shapes)
            uiContours = contours
            uiSelected = chosen
            selectedRole = role
            subtitle.text = summary
            styleChips()
            styleActions()
            if (!merging) hintView.text = flash ?: contextHint()
        }
    }

    private fun summary(): String {
        val n = holds.groupingBy { it.role }.eachCount()
        val parts = ArrayList<String>()
        fun add(role: Role, one: String, many: String) {
            val c = n[role] ?: 0
            if (c > 0) parts.add("$c ${if (c > 1) many else one}")
        }
        add(Role.START, "départ", "départs")
        add(Role.HAND, "prise", "prises")
        add(Role.FOOT, "pied", "pieds")
        add(Role.FINISH, "fin", "fins")
        return if (parts.isEmpty()) NO_HOLD else parts.joinToString(" · ")
    }

    /**
     * Contour du masque `index` : grille booléenne sur-échantillonnée (bilinéaire) autour du masque,
     * tracé lissé, puis points et tracé en coordonnées photo. Null si le masque est vide.
     */
    private fun contour(m: Masks, r: Area, index: Int): Contour? {
        val vw = min(m.w, ceil(m.validW).toInt())
        val vh = min(m.h, ceil(m.validH).toInt())
        var bx0 = vw
        var by0 = vh
        var bx1 = -1
        var by1 = -1
        for (y in 0 until vh) for (x in 0 until vw) {
            if (m.logit(index, x, y) > 0f) {
                if (x < bx0) bx0 = x
                if (x > bx1) bx1 = x
                if (y < by0) by0 = y
                if (y > by1) by1 = y
            }
        }
        if (bx1 < 0) return null
        bx0 = max(0, bx0 - 2)
        by0 = max(0, by0 - 2)
        bx1 = min(vw - 1, bx1 + 2)
        by1 = min(vh - 1, by1 + 2)

        val perCellX = r.w / m.validW
        val perCellY = r.h / m.validH
        val place = RectF(
            r.x0 + bx0 * perCellX, r.y0 + by0 * perCellY,
            r.x0 + (bx1 + 1) * perCellX, r.y0 + (by1 + 1) * perCellY,
        )
        val shrink = min(1f, MAX_CONTOUR_SIDE / max(place.width(), place.height()))
        val ow = max(2, (place.width() * shrink).roundToInt())
        val oh = max(2, (place.height() * shrink).roundToInt())
        val inside = BooleanArray(ow * oh)
        for (oy in 0 until oh) {
            val v = (by0 + (oy + 0.5f) / oh * (by1 + 1 - by0) - 0.5f).coerceIn(0f, m.h - 1f)
            val y0 = v.toInt()
            val y1 = min(m.h - 1, y0 + 1)
            val fy = v - y0
            for (ox in 0 until ow) {
                val u = (bx0 + (ox + 0.5f) / ow * (bx1 + 1 - bx0) - 0.5f).coerceIn(0f, m.w - 1f)
                val x0 = u.toInt()
                val x1 = min(m.w - 1, x0 + 1)
                val fx = u - x0
                val top = m.logit(index, x0, y0) * (1 - fx) + m.logit(index, x1, y0) * fx
                val bottom = m.logit(index, x0, y1) * (1 - fx) + m.logit(index, x1, y1) * fx
                inside[oy * ow + ox] = top * (1 - fy) + bottom * fy > 0f
            }
        }
        val pts = Outline.trace(inside, ow, oh) ?: return null
        for (i in 0 until pts.size / 2) {
            pts[2 * i] = place.left + pts[2 * i] / ow * place.width()
            pts[2 * i + 1] = place.top + pts[2 * i + 1] / oh * place.height()
        }
        return Contour(pts, splinePath(pts))
    }

    // ---- Autocollants ----

    private val stickerHost = object : StickerHost {
        override val meta get() = this@MainActivity.meta
        override fun isPlaced(kind: StickerKind) = stickers.any { it.kind == kind }
        override fun setMeta(meta: BlocMeta) {
            val old = this@MainActivity.meta
            this@MainActivity.meta = meta
            setStickers(anchorEdge(stickers, old, meta))
        }
        override fun place(kind: StickerKind) {
            val bmp = photo ?: return
            if (isPlaced(kind)) return
            val dock = stickerPainter.layout(meta, bmp.width, bmp.height).defaultDock(kind, stickers)
            // Rangé d'emblée : sa position vient de la pile, dans `setStickers`.
            setStickers(stickers + Sticker(kind, 0.5f, 0.5f, compact = kind is StickerKind.OfRule, dock = dock))
        }
        override fun unplace(kind: StickerKind) {
            if (isPlaced(kind)) setStickers(stickers.filter { it.kind != kind })
        }
    }

    /**
     * Un autocollant dont le texte change garde un bord en place : le gauche, ou le droit pour le texte libre posé à
     * droite, qui sinon sortirait de la photo.
     */
    private fun anchorEdge(list: List<Sticker>, old: BlocMeta, new: BlocMeta): List<Sticker> {
        val bmp = photo ?: return list
        val u = StickerPainter.stickerUnit(bmp.width, bmp.height)
        return list.map { s ->
            val after = stickerContent(s.kind, new)?.let { stickerPainter.size(it).w } ?: return@map s
            val before = stickerContent(s.kind, old)?.let { stickerPainter.size(it).w } ?: StickerPainter.EMPTY_WIDTH
            if (after == before) return@map s
            val side = if (s.kind == StickerKind.Note && s.x > 0.5f) -1 else 1
            val d = side * (after - before) / 2 * s.scale * u
            val r = Math.toRadians(s.rotation.toDouble())
            s.copy(
                x = (s.x + (d * kotlin.math.cos(r) / bmp.width).toFloat()).coerceIn(0f, 1f),
                y = (s.y + (d * kotlin.math.sin(r) / bmp.height).toFloat()).coerceIn(0f, 1f),
            )
        }
    }

    /** Toute liste passe par ici : les piles des coins suivent ce qui est ajouté, retiré ou réécrit. */
    private fun setStickers(list: List<Sticker>) {
        stickers = photo?.let { stickerPainter.layout(meta, it.width, it.height).arrange(list).first } ?: list
        wall.showStickers(stickers, meta, stickerStyle)
        // Le premier autocollant posé (ou le dernier retiré) change ce que l'indication enseigne.
        if (hintView.text.toString().let { it == IDLE_HINT || it == STICKER_HINT }) hintView.text = contextHint()
    }

    /** Un toucher sur n'importe quel autocollant : tous passent au style suivant. */
    private fun cycleStickerStyle() {
        stickerStyle = (stickerStyle + 1) % Sticker.STYLE_COUNT
        wall.showStickers(stickers, meta, stickerStyle)
    }

    /** Appui long : le nom, la cotation ou le texte libre ouvrent leur feuille ; une règle rappelle son nom. */
    private fun editSticker(s: Sticker): Unit = when (s.kind) {
        StickerKind.Name -> sheets.name()
        StickerKind.Grade -> sheets.grade()
        StickerKind.Note -> sheets.note()
        is StickerKind.OfRule -> notify(s.kind.rule.label)   // l'icône seule sur la photo ne dit pas son nom
    }

    /**
     * Lâché sur la corbeille : le nom et la cotation quittent la photo mais restent dans le bloc (la galerie en aura besoin) ;
     * une règle ou le texte libre quittent le bloc, car une règle qui s'applique sans figurer sur l'image tromperait.
     */
    private fun trashSticker(s: Sticker) {
        when (val k = s.kind) {
            is StickerKind.OfRule -> meta = meta.withoutRule(k.rule)
            StickerKind.Note -> meta = meta.copy(note = "")
            else -> {}
        }
        setStickers(stickers.filter { it.kind != s.kind })
    }

    override fun onDestroy() {
        sheets.dismiss()
        super.onDestroy()
        try {
            worker.execute { runCatching { sam?.close() }; sam = null }
        } catch (e: RejectedExecutionException) {
            // déjà fermé
        }
        worker.shutdown()
    }

    companion object {
        const val THREADS = 4
        const val BLOC_MIME = "application/vnd.flashboard.bloc"   // les applications qui le conservent proposent Flashboard d'abord
        const val MAX_WINDOWS = 8       // fenêtres encodées gardées (≈ 4 Mo chacune)
        const val WINDOW_FRACTION = 0.4f
        const val MAX_CONTOUR_SIDE = 600f
        const val NO_HOLD = "Aucune prise"
        const val IDLE_HINT = "Touchez une prise pour l'ajouter au bloc"
        const val STICKER_HINT = "Touchez un autocollant pour changer le style · appui long pour le modifier"
        const val SELECTED_HINT = "Sélectionnée. Retouchez-la pour chercher une prise dessus"
        const val READING_HINT = "Lecture · touchez un rôle pour reprendre l'édition"
        const val MERGE_HINT = "Touchez la partie à réunir avec cette prise"
        const val DUPLICATE = 0.8f      // recouvrement au-delà duquel deux contours sont la même prise
        const val MERGE_GAP = 0.04f     // interstice comblé à la fusion, en fraction de la taille des deux prises
    }
}
