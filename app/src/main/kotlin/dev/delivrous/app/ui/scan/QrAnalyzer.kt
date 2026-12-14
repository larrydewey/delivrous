package dev.delivrous.app.ui.scan

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer

/**
 * Reads QR codes from camera frames with ZXing, on the device: no Play
 * services, no network. Only the decoded text leaves this class.
 */
class QrAnalyzer(private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
    }

    override fun analyze(image: ImageProxy) {
        image.use { frame ->
            val plane = frame.planes[0]
            val w = frame.width
            val h = frame.height
            val buffer = plane.buffer
            // Copy the luminance rows without the padding some cameras add.
            val y = ByteArray(w * h)
            val stride = plane.rowStride
            for (row in 0 until h) {
                buffer.position(row * stride)
                buffer.get(y, row * w, w)
            }
            val source = PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false)
            try {
                onText(reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text)
            } catch (_: NotFoundException) {
                // No code in this frame.
            } catch (_: ReaderException) {
                // A code too blurred or damaged to read: try the next frame.
            } finally {
                reader.reset()
            }
        }
    }
}
