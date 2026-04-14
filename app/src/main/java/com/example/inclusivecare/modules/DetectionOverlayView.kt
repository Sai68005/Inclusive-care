package com.example.inclusivecare.modules

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

class DetectionOverlayView(context: Context, attrs: AttributeSet) : View(context, attrs) {

    private var results: List<Pair<RectF, String>> = emptyList()

    // 🔴 Box paint
    private val boxPaint = Paint().apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    var detections: List<Pair<RectF, String>> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    // 🟡 Text paint
    private val textPaint = Paint().apply {
        color = Color.YELLOW
        textSize = 50f
        style = Paint.Style.FILL
    }

    // 📦 Update detections
    fun setResults(detections: List<Pair<RectF, String>>) {
        results = detections
        invalidate()
    }

    // 🎨 Draw boxes
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        for ((rect, label) in results) {
            canvas.drawRect(rect, boxPaint)
            canvas.drawText(label, rect.left, rect.top - 10f, textPaint)
        }
    }
}