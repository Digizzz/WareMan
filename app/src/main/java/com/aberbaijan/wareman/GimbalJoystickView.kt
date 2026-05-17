package com.aberbaijan.wareman

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.sqrt

/**
 * Joystick 2D a molla per il controllo in velocità del gimbal.
 *   - Drag verticale   → pitch speed  (su = positivo, giù = negativo)
 *   - Drag orizzontale → yaw speed    (destra = positivo, sinistra = negativo)
 *   - Rilascio         → thumb torna al centro, invia stop (speed = 0)
 * Valori normalizzati -1..+1 passati ai callback.
 */
class GimbalJoystickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** Chiamato ad ogni movimento del dito: pitch e yaw normalizzati -1..+1 */
    var onVelocity: ((pitch: Float, yaw: Float) -> Unit)? = null

    /** Chiamato quando il dito viene sollevato */
    var onStop: (() -> Unit)? = null

    /** True mentre l'utente trascina il joystick */
    var isTracking: Boolean = false
        private set

    // Posizione normalizzata del thumb (-1..+1)
    private var thumbNormX = 0f  // → yaw
    private var thumbNormY = 0f  // → -pitch (drag-down = pitchNorm negativo)

    // ── Paint ────────────────────────────────────────────────────────────────
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A1A1A")
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#39FF14")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#333333")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#39FF14")
        style = Paint.Style.FILL
    }
    private val thumbInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A1A1A")
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#666666")
        textSize = 22f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    // ── Geometria ─────────────────────────────────────────────────────────────
    private var cx = 0f
    private var cy = 0f
    private var trackR = 0f
    private var thumbR = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f
        cy = h / 2f
        trackR = (minOf(w, h) / 2f - 6f).coerceAtLeast(1f)
        thumbR = (trackR * 0.30f).coerceAtLeast(0.1f)
    }

    // ── Disegno ───────────────────────────────────────────────────────────────
    override fun onDraw(canvas: Canvas) {
        if (trackR <= 0f) return

        // Sfondo cerchio
        canvas.drawCircle(cx, cy, trackR, bgPaint)
        canvas.drawCircle(cx, cy, trackR, ringPaint)

        // Assi di riferimento
        canvas.drawLine(cx - trackR * 0.85f, cy, cx + trackR * 0.85f, cy, axisPaint)
        canvas.drawLine(cx, cy - trackR * 0.85f, cx, cy + trackR * 0.85f, axisPaint)

        // Label assi
        canvas.drawText("P", cx, cy - trackR * 0.6f + labelPaint.textSize * 0.4f, labelPaint)
        canvas.drawText("Y", cx + trackR * 0.75f, cy + labelPaint.textSize * 0.4f, labelPaint)

        // Thumb
        val travelR = (trackR - thumbR).coerceAtLeast(0f)
        val thumbX = cx + thumbNormX * travelR
        val thumbY = cy + thumbNormY * travelR
        canvas.drawCircle(thumbX, thumbY, thumbR, thumbPaint)
        canvas.drawCircle(thumbX, thumbY, thumbR * 0.4f, thumbInnerPaint)
    }

    // ── Touch ─────────────────────────────────────────────────────────────────
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isTracking = true
                parent?.requestDisallowInterceptTouchEvent(true)
                handleMove(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isTracking) handleMove(event.x, event.y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isTracking = false
                parent?.requestDisallowInterceptTouchEvent(false)
                thumbNormX = 0f
                thumbNormY = 0f
                invalidate()
                onStop?.invoke()
            }
        }
        return true
    }

    private fun handleMove(rawX: Float, rawY: Float) {
        val travelR = (trackR - thumbR).coerceAtLeast(1f)
        var dx = rawX - cx
        var dy = rawY - cy

        // Clamp al cerchio (non al quadrato)
        val dist = sqrt((dx * dx + dy * dy).toDouble()).toFloat()
        if (dist > travelR) {
            val scale = travelR / dist
            dx *= scale
            dy *= scale
        }

        thumbNormX = (dx / travelR).coerceIn(-1f, 1f)
        thumbNormY = (dy / travelR).coerceIn(-1f, 1f)

        // Pitch: drag-up (negativo Y) = pitch positivo (guarda su)
        val pitchNorm = -thumbNormY
        val yawNorm = thumbNormX

        onVelocity?.invoke(pitchNorm, yawNorm)
        invalidate()
    }
}
