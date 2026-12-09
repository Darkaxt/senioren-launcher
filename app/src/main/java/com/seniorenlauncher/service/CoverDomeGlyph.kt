package com.seniorenlauncher.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * The picture inside one of the two domes we took from emporia.
 *
 * The domes are translucent: emporia draws a torch bulb and a camera on the screen underneath and
 * they shine through the moulded plastic. Taking the dome's *function* without taking its picture
 * would leave her pressing a camera to be spoken to, so each of our domes draws its own glyph over
 * emporia's on plain black.
 *
 * Drawn rather than imported: these are two shapes, and at this size a hand-drawn stroke can be
 * made far heavier than the thin line art emporia uses. She has severe low vision and
 * nothing in the other, so weight is the whole point -- the dome aperture limits how big the glyph
 * can be, which leaves thickness and plain white on plain black as the only contrast left to give.
 */
class CoverDomeGlyph(
    context: Context,
    private val kind: Kind,
    /** The dome aperture's own height; the glyph is sized from this, not from the window. */
    private val apertureHeight: Int,
    /** How far below the aperture's centre to draw, so the glyph sits lower in the plastic. */
    private val dropPx: Int,
) : View(context) {

    enum class Kind {
        /** A loudspeaker: press to have the screen read out. */
        SPEAKER,

        /** A microphone: press to say a command. */
        MICROPHONE,
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val path = Path()
    private val oval = RectF()

    /**
     * Whether this dome is doing something right now, drawn as a straight inversion: black glyph on
     * a white dome. The dome aperture is 220 by 94 pixels and she has severe low vision,
     * so a badge or an outline would be lost. Swapping which of the two is light is the largest
     * change this much space can carry, and she can see it without resolving the shape at all.
     */
    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            fill.color = if (value) Color.BLACK else Color.WHITE
            stroke.color = fill.color
            setBackgroundColor(if (value) Color.WHITE else Color.BLACK)
            invalidate()
        }

    init {
        setBackgroundColor(Color.BLACK)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        // The window is taller than the aperture by the drop, so that its top edge can stay over
        // emporia's own glyph while ours sits lower; half the drop moves the centre accordingly.
        val cy = height / 2f + dropPx / 2f
        // Sized so the glyph always fits the aperture whole, but taken as close to its height as
        // the shapes allow: the aperture is small and anything smaller than it is wasted.
        val r = minOf(width * 0.5f, apertureHeight * 0.46f)
        when (kind) {
            Kind.SPEAKER -> drawSpeaker(canvas, cx, cy, r)
            Kind.MICROPHONE -> drawMicrophone(canvas, cx, cy, r)
        }
    }

    private fun drawSpeaker(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // Body and cone as one filled shape: a solid block reads at a glance where an outline does
        // not.
        canvas.drawRect(cx - r * 1.05f, cy - r * 0.32f, cx - r * 0.45f, cy + r * 0.32f, fill)
        path.reset()
        path.moveTo(cx - r * 0.50f, cy - r * 0.34f)
        path.lineTo(cx + r * 0.05f, cy - r * 0.92f)
        path.lineTo(cx + r * 0.05f, cy + r * 0.92f)
        path.lineTo(cx - r * 0.50f, cy + r * 0.34f)
        path.close()
        canvas.drawPath(path, fill)

        stroke.strokeWidth = r * 0.24f
        for (radius in floatArrayOf(r * 0.45f, r * 0.80f)) {
            oval.set(cx + r * 0.05f - radius, cy - radius, cx + r * 0.05f + radius, cy + radius)
            canvas.drawArc(oval, -52f, 104f, false, stroke)
        }
    }

    private fun drawMicrophone(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // The capsule, filled, with the cradle and stand in heavy strokes under it. A microphone is
        // a narrower shape than a loudspeaker, so it is deliberately drawn fatter than its real
        // proportions to carry the same weight through the dome.
        oval.set(cx - r * 0.50f, cy - r * 1.00f, cx + r * 0.50f, cy + r * 0.22f)
        canvas.drawRoundRect(oval, r * 0.50f, r * 0.50f, fill)

        stroke.strokeWidth = r * 0.24f
        val cradle = r * 0.72f
        oval.set(cx - cradle, cy - r * 0.18f - cradle, cx + cradle, cy - r * 0.18f + cradle)
        canvas.drawArc(oval, 20f, 140f, false, stroke)
        canvas.drawLine(cx, cy + r * 0.54f, cx, cy + r * 0.86f, stroke)
        canvas.drawLine(cx - r * 0.46f, cy + r * 0.90f, cx + r * 0.46f, cy + r * 0.90f, stroke)
    }
}
