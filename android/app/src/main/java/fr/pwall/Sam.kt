package fr.pwall

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** Ce que l'encodeur retient d'une image : ses embeddings et la mise à l'échelle appliquée. */
class Embedding(
    val emb: FloatArray,
    val scale: Float,
    val scaledW: Int,
    val scaledH: Int,
)

/** Les trois masques (du plus fin au plus large) rendus pour un point, en logits basse résolution. */
class Masks(
    val logits: FloatArray,
    val w: Int,
    val h: Int,
    val scores: FloatArray,
    val validW: Float,
    val validH: Float,
) {
    /** Le masque fin, sauf si le masque moyen a un score nettement supérieur. */
    fun defaultIndex(): Int = if (scores[1] - scores[0] > 0.06f) 1 else 0

    fun logit(index: Int, x: Int, y: Int): Float = logits[index * w * h + y * w + x]
}

class Sam(ctx: Context, quantized: Boolean, nnapi: Boolean, threads: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val enc: OrtSession
    private val dec: OrtSession

    /** Encodage positionnel dense de SAM : il ne dépend que du modèle, pas de l'image. Gardé du premier encode(). */
    private var pos: FloatArray? = null

    init {
        val suffix = if (quantized) "_quantized" else ""
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            if (nnapi) addNnapi()
        }
        enc = env.createSession(ctx.assets.open("vision_encoder$suffix.onnx").use { it.readBytes() }, opts)
        dec = env.createSession(ctx.assets.open("prompt_encoder_mask_decoder$suffix.onnx").use { it.readBytes() }, opts)
    }

    fun encode(bmp: Bitmap): Embedding {
        val scale = SIDE.toFloat() / max(bmp.width, bmp.height)
        val nw = (bmp.width * scale).roundToInt().coerceIn(1, SIDE)
        val nh = (bmp.height * scale).roundToInt().coerceIn(1, SIDE)
        val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
        val px = IntArray(nw * nh)
        scaled.getPixels(px, 0, nw, 0, 0, nw, nh)
        val plane = SIDE * SIDE
        val data = FloatArray(3 * plane)
        for (y in 0 until nh) {
            for (x in 0 until nw) {
                val p = px[y * nw + x]
                val i = y * SIDE + x
                data[i] = (((p shr 16) and 255) / 255f - 0.485f) / 0.229f
                data[plane + i] = (((p shr 8) and 255) / 255f - 0.456f) / 0.224f
                data[2 * plane + i] = ((p and 255) / 255f - 0.406f) / 0.225f
            }
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong())).use { input ->
            enc.run(mapOf("pixel_values" to input)).use { out ->
                if (pos == null) pos = floats(out.get("image_positional_embeddings").get() as OnnxTensor)
                return Embedding(floats(out.get("image_embeddings").get() as OnnxTensor), scale, nw, nh)
            }
        }
    }

    /** x et y sont en pixels de l'image passée à encode(). */
    fun decode(e: Embedding, x: Float, y: Float): Masks {
        val shape = longArrayOf(1, 256, 64, 64)
        val emb = OnnxTensor.createTensor(env, FloatBuffer.wrap(e.emb), shape)
        val pos = OnnxTensor.createTensor(env, FloatBuffer.wrap(checkNotNull(pos) { "decode avant encode" }), shape)
        val pts = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(x * e.scale, y * e.scale)), longArrayOf(1, 1, 1, 2))
        val labels = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(1)), longArrayOf(1, 1, 1))
        try {
            val inputs = mapOf(
                "image_embeddings" to emb,
                "image_positional_embeddings" to pos,
                "input_points" to pts,
                "input_labels" to labels,
            )
            dec.run(inputs).use { out ->
                val scores = floats(out.get("iou_scores").get() as OnnxTensor)
                val masks = out.get("pred_masks").get() as OnnxTensor
                val dims = masks.info.shape
                val mh = dims[dims.size - 2].toInt()
                val mw = dims[dims.size - 1].toInt()
                return Masks(
                    floats(masks), mw, mh, scores,
                    e.scaledW.toFloat() / SIDE * mw,
                    e.scaledH.toFloat() / SIDE * mh,
                )
            }
        } finally {
            emb.close(); pos.close(); pts.close(); labels.close()
        }
    }

    private fun floats(t: OnnxTensor): FloatArray {
        val b = t.floatBuffer
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    override fun close() {
        enc.close()
        dec.close()
        pos = null
    }

    companion object {
        const val SIDE = 1024
    }
}
