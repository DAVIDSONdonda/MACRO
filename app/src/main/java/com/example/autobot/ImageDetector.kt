package com.example.autobot

import android.graphics.Bitmap
import android.graphics.Point
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min

data class DetectionHit(
    val found: Boolean,
    val clickX: Float,
    val clickY: Float,
    val confidence: Double
)

class ImageDetector {

    fun detectInZone(
        screenBitmap: Bitmap,
        templateBitmap: Bitmap,
        zone: RectZone,
        threshold: Double = 0.70
    ): DetectionHit {
        val safeLeft = max(0, min(zone.left, screenBitmap.width - 1))
        val safeTop = max(0, min(zone.top, screenBitmap.height - 1))
        val safeWidth = max(1, min(zone.width, screenBitmap.width - safeLeft))
        val safeHeight = max(1, min(zone.height, screenBitmap.height - safeTop))

        val roiBitmap = Bitmap.createBitmap(screenBitmap, safeLeft, safeTop, safeWidth, safeHeight)

        return try {
            if (templateBitmap.width > roiBitmap.width || templateBitmap.height > roiBitmap.height) {
                return DetectionHit(false, 0f, 0f, 0.0)
            }

            val roiRgba = Mat()
            val tplRgba = Mat()
            val roiGray = Mat()
            val tplGray = Mat()

            try {
                Utils.bitmapToMat(roiBitmap, roiRgba)
                Utils.bitmapToMat(templateBitmap, tplRgba)

                Imgproc.cvtColor(roiRgba, roiGray, Imgproc.COLOR_RGBA2GRAY)
                Imgproc.cvtColor(tplRgba, tplGray, Imgproc.COLOR_RGBA2GRAY)

                val resultCols = roiGray.cols() - tplGray.cols() + 1
                val resultRows = roiGray.rows() - tplGray.rows() + 1
                if (resultCols <= 0 || resultRows <= 0) {
                    return DetectionHit(false, 0f, 0f, 0.0)
                }

                val resultMat = Mat(resultRows, resultCols, CvType.CV_32FC1)
                try {
                    Imgproc.matchTemplate(roiGray, tplGray, resultMat, Imgproc.TM_CCOEFF_NORMED)

                    val minMaxLoc = Core.minMaxLoc(resultMat)
                    val maxVal = minMaxLoc.maxVal
                    val maxLoc: Point = minMaxLoc.maxLoc

                    if (maxVal >= threshold) {
                        val centerX = safeLeft + maxLoc.x + tplGray.cols() / 2.0
                        val centerY = safeTop + maxLoc.y + tplGray.rows() / 2.0
                        DetectionHit(
                            found = true,
                            clickX = centerX.toFloat(),
                            clickY = centerY.toFloat(),
                            confidence = maxVal
                        )
                    } else {
                        DetectionHit(false, 0f, 0f, maxVal)
                    }
                } finally {
                    resultMat.release()
                }
            } finally {
                roiRgba.release()
                tplRgba.release()
                roiGray.release()
                tplGray.release()
            }
        } finally {
            roiBitmap.recycle()
        }
    }
}
