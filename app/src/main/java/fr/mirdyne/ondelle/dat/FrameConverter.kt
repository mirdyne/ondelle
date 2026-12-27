package fr.mirdyne.ondelle.dat

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * Conversion d'une trame vidéo I420 (YUV 4:2:0 planaire) en [Bitmap] ARGB_8888.
 *
 * Format d'entrée attendu, sans padding ni stride :
 * plan Y (`width * height` octets), puis plan U, puis plan V
 * (chacun `ceil(width / 2) * ceil(height / 2)` octets).
 * Les dimensions impaires sont acceptées : le dernier échantillon de chrominance
 * couvre alors un seul pixel en bordure.
 *
 * Conversion couleur BT.601 en plage limitée (studio swing), l'usage vidéo
 * standard pour l'I420 : Y dans [16, 235], U/V dans [16, 240].
 *
 * Aucune allocation intermédiaire superflue : un seul tableau de pixels,
 * réutilisé comme source du bitmap. Le buffer d'entrée n'est pas modifié
 * (lecture absolue sur un duplicata, position d'origine inchangée) ; la
 * conversion lit à partir de sa position courante.
 */
object FrameConverter {

    /** Garde-fous contre les dimensions aberrantes et les débordements d'index. */
    private const val MAX_DIMENSION = 8192
    private const val MAX_PIXELS = 8_388_608 // 4096 x 2048, très au-delà d'un aperçu.

    /**
     * Convertit [buffer] (I420 contigu, [width] x [height]) en bitmap ARGB_8888.
     *
     * Retourne `null` — trame à ignorer plutôt que crash de l'aperçu — si les
     * dimensions sont invalides ou excessives, si le buffer contient moins
     * d'octets que la trame complète, ou si l'allocation échoue.
     */
    fun i420ToBitmap(buffer: ByteBuffer, width: Int, height: Int): Bitmap? {
        if (width <= 0 || height <= 0) return null
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) return null

        // Arithmétique en Long avant tout cast : aucun débordement possible,
        // les bornes ci-dessus garantissent ensuite des Int sûrs.
        val pixelCount = width.toLong() * height.toLong()
        if (pixelCount > MAX_PIXELS) return null

        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val ySize = pixelCount.toInt()
        val chromaSize = chromaWidth * chromaHeight
        val requiredBytes = ySize.toLong() + 2L * chromaSize.toLong()

        val source = buffer.duplicate()
        if (source.remaining().toLong() < requiredBytes) return null
        val base = source.position()
        val uBase = base + ySize
        val vBase = uBase + chromaSize

        return try {
            val pixels = IntArray(ySize)

            for (row in 0 until height) {
                val yRow = base + row * width
                val chromaRow = (row / 2) * chromaWidth
                val pixelRow = row * width

                // Un échantillon U/V couvre deux pixels horizontaux : on le
                // lit une fois et on précalcule ses contributions aux canaux.
                var column = 0
                while (column < width) {
                    val chromaIndex = chromaRow + column / 2
                    val u = (source.get(uBase + chromaIndex).toInt() and 0xFF) - 128
                    val v = (source.get(vBase + chromaIndex).toInt() and 0xFF) - 128
                    // Coefficients BT.601 plage limitée en virgule fixe x1024 :
                    // R = 1.164(Y-16) + 1.596(V-128)
                    // G = 1.164(Y-16) - 0.813(V-128) - 0.391(U-128)
                    // B = 1.164(Y-16) + 2.018(U-128)
                    val rChroma = 1634 * v
                    val gChroma = -833 * v - 400 * u
                    val bChroma = 2066 * u

                    pixels[pixelRow + column] = argb(
                        y = source.get(yRow + column).toInt() and 0xFF,
                        rChroma = rChroma,
                        gChroma = gChroma,
                        bChroma = bChroma,
                    )
                    if (column + 1 < width) {
                        pixels[pixelRow + column + 1] = argb(
                            y = source.get(yRow + column + 1).toInt() and 0xFF,
                            rChroma = rChroma,
                            gChroma = gChroma,
                            bChroma = bChroma,
                        )
                    }
                    column += 2
                }
            }

            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            // Aperçu temps réel : perdre une trame vaut mieux que tuer le processus.
            null
        }
    }

    /** Un pixel ARGB opaque à partir de Y et des contributions de chrominance. */
    private fun argb(y: Int, rChroma: Int, gChroma: Int, bChroma: Int): Int {
        val yScaled = 1192 * (y - 16) // 1.164 x 1024
        val r = clamp255((yScaled + rChroma + 512) shr 10)
        val g = clamp255((yScaled + gChroma + 512) shr 10)
        val b = clamp255((yScaled + bChroma + 512) shr 10)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun clamp255(value: Int): Int = when {
        value < 0 -> 0
        value > 255 -> 255
        else -> value
    }
}
