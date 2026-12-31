package com.x7.privateai

import android.animation.ValueAnimator
import android.os.SystemClock

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.View
import kotlin.math.*

val ink = Color.rgb(26, 27, 30)
val surface = Color.rgb(248, 249, 250)
val raised = Color.rgb(241, 242, 244)
val border = Color.rgb(222, 224, 228)
val muted = Color.rgb(98, 103, 113)
val actionBlue = Color.rgb(33, 91, 186)
val teal = Color.rgb(5, 116, 103)
val amber = Color.rgb(161, 98, 14)
val danger = Color.rgb(183, 41, 54)

fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

fun Context.shape(color: Int, radius: Int, edge: Int? = null) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
    if (edge != null) setStroke(max(1, dp(1)), edge)
}

fun Context.press(color: Int = Color.TRANSPARENT, radius: Int = 6, edge: Int? = null) =
    RippleDrawable(ColorStateList.valueOf(if (color == ink) 0x40FFFFFF else 0x18000000),
        shape(color, radius, edge), shape(Color.WHITE, radius))

enum class Symbol { History, New, Lock, Send, Stop, Feather, Idea, Text, Arrow, Left, Check, Delete,
    Down, Close, Refresh, Model, Shield, Info, Plus, Photo, Grid, Spark, Copy, Edit, Gear, Code, Share, Mic }

class Glyph(context: Context, private val symbol: Symbol, private val tint: Int, private val size: Int) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    override fun onDraw(canvas: Canvas) = with(canvas) {
        val scale = context.dp(size) / 24f
        translate((width - scale * 24f) / 2f, (height - scale * 24f) / 2f)
        scale(scale, scale)
        fun line(vararg points: Int) {
            path.reset()
            path.moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 2) path.lineTo(points[i].toFloat(), points[i + 1].toFloat())
            drawPath(path, pen)
        }
        fun arc(start: Float, sweep: Float) = drawArc(3f,3f,21f,21f,start,sweep,false,pen)
        pen.style = Paint.Style.STROKE
        when (symbol) {
            Symbol.History -> { line(3,8,21,8); line(3,16,15,16) }
            Symbol.New -> {
                path.reset(); path.moveTo(12f,4f); path.lineTo(6f,4f); path.quadTo(3f,4f,3f,7f)
                path.lineTo(3f,18f); path.quadTo(3f,21f,6f,21f); path.lineTo(17f,21f)
                path.quadTo(20f,21f,20f,18f); path.lineTo(20f,12f); drawPath(path, pen)
                line(9,15,10,11,18,3,21,6,13,14,9,15)
            }
            Symbol.Lock -> {
                drawRoundRect(5f,10f,19f,21f,3f,3f,pen)
                drawArc(8f,3f,16f,11f,180f,180f,false,pen)
                line(8,7,8,10); line(16,7,16,10); line(12,15,12,16)
            }
            Symbol.Send -> { pen.strokeWidth = 2.4f; line(5,11,12,4,19,11); line(12,4,12,20) }
            Symbol.Stop -> { pen.style = Paint.Style.FILL; drawRoundRect(5f,5f,19f,19f,2.7f,2.7f,pen) }
            Symbol.Feather -> {
                path.reset(); path.moveTo(6f,17f); path.cubicTo(5f,9f,15f,1f,21f,3f)
                path.cubicTo(21f,10f,17f,18f,6f,17f); drawPath(path, pen)
                line(3,21,14,10); line(11,13,16,13)
            }
            Symbol.Text -> {
                drawRoundRect(5f,3f,19f,21f,2.7f,2.7f,pen)
                line(9,8,15,8); line(9,12,15,12); line(9,16,12,16)
            }
            Symbol.Idea -> {
                path.reset(); path.moveTo(9f,17f); path.cubicTo(9f,14f,5f,13.3f,5f,9f)
                path.cubicTo(5f,0f,19f,0f,19f,9f); path.cubicTo(19f,13.3f,15f,14f,15f,17f)
                path.close(); drawPath(path, pen); line(10,21,14,21)
            }
            Symbol.Arrow -> { line(6,18,18,6); line(7,6,18,6,18,17) }
            Symbol.Left -> { line(20,12,4,12); line(11,5,4,12,11,19) }
            Symbol.Check -> line(4,13,9,18,20,6)
            Symbol.Delete -> {
                line(3,6,21,6); line(9,3,15,3); line(6,6,7,21,17,21,18,6)
                line(10,10,10,17); line(14,10,14,17)
            }
            Symbol.Down -> line(6,9,12,15,18,9)
            Symbol.Close -> { line(6,6,18,18); line(18,6,6,18) }
            Symbol.Refresh -> { arc(210f,294f); line(4,3,4,9,10,9) }
            Symbol.Model -> {
                drawRoundRect(5f,5f,19f,19f,3f,3f,pen); drawRect(9f,9f,15f,15f,pen)
                for (p in listOf(9,15)) { line(p,2,p,5); line(p,19,p,22); line(2,p,5,p); line(19,p,22,p) }
            }
            Symbol.Shield -> {
                path.reset(); path.moveTo(12f,2f); path.lineTo(20f,5f)
                path.cubicTo(21f,14f,17f,19f,12f,22f); path.cubicTo(7f,19f,3f,14f,4f,5f)
                path.close(); drawPath(path,pen); line(8,12,11,15,16,9)
            }
            Symbol.Info -> { arc(0f,360f); line(12,11,12,16); drawCircle(12f,7.5f,.4f,pen) }
            Symbol.Plus -> { line(5,12,19,12); line(12,5,12,19) }
            Symbol.Mic -> {
                drawRoundRect(9f,2f,15f,14f,3f,3f,pen)
                drawArc(5f,4f,19f,18f,0f,180f,false,pen)
                line(12,18,12,22); line(9,22,15,22)
            }
            Symbol.Share -> { line(9,8,13,4,17,8); line(13,4,13,15); line(6,11,6,20,20,20,20,11) }
            Symbol.Photo -> {
                drawRoundRect(3f,4f,21f,20f,3f,3f,pen)
                drawCircle(9f,9f,1.5f,pen)
                line(4,18,9,13,12,16,17,11,21,15)
            }
            Symbol.Grid -> for (x in listOf(3.5f,13.5f)) for (y in listOf(3.5f,13.5f))
                drawRoundRect(x, y, x + 7f, y + 7f, 2f, 2f, pen)
            Symbol.Spark -> {
                path.reset(); path.moveTo(12f,2f)
                path.quadTo(13.2f,10.8f,22f,12f); path.quadTo(13.2f,13.2f,12f,22f)
                path.quadTo(10.8f,13.2f,2f,12f); path.quadTo(10.8f,10.8f,12f,2f)
                path.close(); drawPath(path, pen)
            }
            Symbol.Copy -> { drawRoundRect(4f,4f,16f,16f,2.5f,2.5f,pen); drawRoundRect(8f,8f,20f,20f,2.5f,2.5f,pen) }
            Symbol.Edit -> {
                path.reset(); path.moveTo(4f,20f); path.lineTo(5f,16f); path.lineTo(16f,5f)
                path.quadTo(17.5f,3.5f,19f,5f); path.quadTo(20.5f,6.5f,19f,8f); path.lineTo(8f,19f)
                path.close(); drawPath(path, pen); line(14,7,17,10)
            }
            Symbol.Gear -> {
                drawCircle(12f,12f,3.4f,pen)
                for (step in 0 until 8) {
                    val angle = PI * step / 4
                    val cos = cos(angle); val sin = sin(angle)
                    line((12 + 6.6 * cos).toInt(), (12 + 6.6 * sin).toInt(),
                        (12 + 9.6 * cos).toInt(), (12 + 9.6 * sin).toInt())
                }
            }
            Symbol.Code -> { line(9,8,4,12,9,16); line(15,8,20,12,15,16); line(14,6,10,18) }
        }
        Unit
    }
}

class ResponseIndicator(context: Context) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strands = 17
    private val segments = 48
    private val x = FloatArray(segments) { cos(2 * PI * it / segments).toFloat() }
    private val y = FloatArray(segments) { sin(2 * PI * it / segments).toFloat() }
    private val cx = FloatArray(segments) { x[it] * x[it] - y[it] * y[it] }
    private val cy = FloatArray(segments) { 2 * x[it] * y[it] }
    private val dx = FloatArray(segments) { cx[it] * x[it] - cy[it] * y[it] }
    private val dy = FloatArray(segments) { cx[it] * y[it] + cy[it] * x[it] }
    private val radius = FloatArray(segments)
    private val heightOffset = FloatArray(segments)
    private val vertices = FloatArray(strands * segments * 6)
    private val opacity = IntArray(strands * segments * 3)
    private val triangles = ShortArray(strands * segments * 12).also { out ->
        var index = 0
        for (i in 0 until strands) for (j in 0 until segments) {
            val first = (i * segments + j) * 3
            val next = (i * segments + (j + 1) % segments) * 3
            for (edge in 0..1) {
                out[index++] = (first + edge).toShort()
                out[index++] = (next + edge).toShort()
                out[index++] = (first + edge + 1).toShort()
                out[index++] = (first + edge + 1).toShort()
                out[index++] = (next + edge).toShort()
                out[index++] = (next + edge + 1).toShort()
            }
        }
    }
    private val nextFrame = Runnable { invalidate() }
    private var visible = false
    private val period = 4200L
    private val tintTransform = Matrix()
    private val color = LinearGradient(-55f, -32f, 60f, 28f,
        intArrayOf(0xFF294BD1.toInt(),0xFF548EF8.toInt(),0xFF4BB3E4.toInt(),0xFF335DE5.toInt()),
        floatArrayOf(0f,.34f,.65f,1f), Shader.TileMode.CLAMP)

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        if (visible) invalidate() else removeCallbacks(nextFrame)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) invalidate() else removeCallbacks(nextFrame)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextFrame)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val motion = ValueAnimator.areAnimatorsEnabled()
        val phase = if (motion) 2 * PI * (SystemClock.uptimeMillis() % period) / period else 0.0
        val t = sin(phase).toFloat()
        val b = cos(phase).toFloat()
        val wave = sin(phase * 2).toFloat()
        val scale = min(height / 138f, width / 153f) * (1f + .026f * wave)
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale,scale)
        canvas.save()
        canvas.rotate(-16f + 10f * t + (phase * 180 / PI).toFloat())
        tintTransform.setRotate(22f * wave)
        color.setLocalMatrix(tintTransform)
        pen.shader = color
        for (j in 0 until segments) {
            radius[j] = 47f + 5.1f * (dy[j] * b + dx[j] * t)
            heightOffset[j] = -5.8f * (cx[j] * b + cy[j] * t)
        }
        for (i in 0 until strands) {
            val v = 2 * PI * i / strands + phase
            val a = cos(v).toFloat()
            val d = sin(v).toFloat()
            for (j in 0 until segments) {
                val r = radius[j] + 12f * (cx[j] * a - cy[j] * d)
                val px = r * x[j] + 6.7f * (dx[j] * a - dy[j] * d)
                val py = (.84f + .045f * t) * r * y[j] + 11f * (cy[j] * a + cx[j] * d) + heightOffset[j]
                val k = (i * segments + j) * 6
                vertices[k+2] = px
                vertices[k+3] = py
            }
            val alpha = (124 + 70 * cos(v - phase * 3)).toInt()
            val whiteCore = (alpha shl 24) or 0x00FFFFFF
            for (j in 0 until segments) {
                val k = (i * segments + j) * 6
                val previous = if (j == 0) k + (segments - 1) * 6 else k - 6
                val next = if (j == segments - 1) k - (segments - 1) * 6 else k + 6
                val nx = vertices[next+3] - vertices[previous+3]
                val ny = vertices[previous+2] - vertices[next+2]
                val s = 2.9f / sqrt(nx * nx + ny * ny + .00001f)
                vertices[k] = vertices[k+2] - nx * s
                vertices[k+1] = vertices[k+3] - ny * s
                vertices[k+4] = vertices[k+2] + nx * s
                vertices[k+5] = vertices[k+3] + ny * s
                opacity[k/2 + 1] = whiteCore
            }
        }
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertices.size, vertices, 0,
            vertices, 0, opacity, 0, triangles, 0, triangles.size, pen)
        canvas.restore()
        removeCallbacks(nextFrame)
        if (visible && motion && hasWindowFocus() && isAttachedToWindow) postOnAnimationDelayed(nextFrame,40L)
    }
}
