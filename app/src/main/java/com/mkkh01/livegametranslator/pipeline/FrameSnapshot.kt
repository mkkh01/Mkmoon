package com.mkkh01.livegametranslator.pipeline

import android.graphics.Bitmap

/** One captured frame handed from the capture layer to the processing pipeline. */
data class FrameSnapshot(
    val bitmap: Bitmap,
    val capturedAtMs: Long,
)
