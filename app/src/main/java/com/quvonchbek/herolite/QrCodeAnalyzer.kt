package com.quvonchbek.herolite

import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage

class QrCodeAnalyzer(
    private val shouldScan: () -> Boolean,
    private val onQrCodeDetected: (String) -> Unit
) : ImageAnalysis.Analyzer {

    constructor(onQrCodeDetected: (String) -> Unit) : this({ true }, onQrCodeDetected)

    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
    )

    @Volatile
    private var lastScannedText: String? = null

    @Volatile
    private var lastScannedTimestamp: Long = 0L

    fun resetLastScan() {
        lastScannedText = null
        lastScannedTimestamp = 0L
    }

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        if (!shouldScan()) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage != null) {
            val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
            scanner.process(image)
                .addOnSuccessListener { barcodes ->
                    for (barcode in barcodes) {
                        val rawValue = barcode.rawValue ?: barcode.displayValue
                        if (!rawValue.isNullOrBlank()) {
                            val now = System.currentTimeMillis()
                            if (rawValue != lastScannedText || (now - lastScannedTimestamp) > 4000) {
                                lastScannedText = rawValue
                                lastScannedTimestamp = now
                                onQrCodeDetected(rawValue)
                            }
                            break
                        }
                    }
                }
                .addOnCompleteListener {
                    imageProxy.close()
                }
        } else {
            imageProxy.close()
        }
    }
}
