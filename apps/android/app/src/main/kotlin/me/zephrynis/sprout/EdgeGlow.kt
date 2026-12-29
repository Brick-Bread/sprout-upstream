package me.zephrynis.sprout

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.util.AttributeSet
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.animation.AnimationUtils
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A soft light along the edges of the display that slowly travels around while the app loads.
 *
 * How far the light reaches into the display does not change, so that is drawn once, as a mask. Each frame only turns
 * the colours behind it, which costs next to nothing and looks the same on every version of Android.
 */
class EdgeGlow(context: Context, attributes: AttributeSet? = null) : View(context, attributes) {
    private val density = resources.displayMetrics.density
    private var corners = FloatArray(8)
    private var mask: Bitmap? = null
    private val turn = Matrix()
    private val light = BitmapShader(drawWheel(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { shader = light }

    /** When it was first drawn. Counted from there, because starting the app can hold up the first frame. */
    private var litAt = NEVER
    private var fadesAt = NEVER
    private var isWanted = false

    /** How bright it was when it was last asked to shine, which is more than nothing if it was still fading. */
    private var brightnessBefore = 0f

    /** From 0 to 1, as of the last frame. */
    internal var brightness = 0f
        private set

    private val leave = Runnable { if (!isWanted) visibility = GONE }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Shines until [end]. */
    fun begin() {
        if (isWanted) return
        isWanted = true
        brightnessBefore = brightness
        litAt = NEVER
        fadesAt = NEVER
        visibility = VISIBLE
        invalidate()
    }

    /** Fades, but not before it was there for long enough to be more than a flicker. */
    fun end() {
        if (!isWanted) return
        isWanted = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val mask = mask ?: return
        val now = AnimationUtils.currentAnimationTimeMillis()
        if (litAt == NEVER) litAt = now
        if (!isWanted && fadesAt == NEVER) fadesAt = max(now, litAt + SHORTEST_MS)

        val isMoving = ValueAnimator.areAnimatorsEnabled()
        brightness = if (isMoving) brightnessAt(now) else if (now < fadesAt) 1f else 0f
        if (brightness > 0f) {
            // Turned as if the display were a square, so that the light takes as long for a short edge as for a long one.
            turn.setTranslate(-WHEEL_PX / 2f, -WHEEL_PX / 2f)
            turn.postScale(WHEEL_REACH * 2 / WHEEL_PX, WHEEL_REACH * 2 / WHEEL_PX)
            turn.postRotate(if (isMoving) 360f * ((now - litAt) % ROUND_MS) / ROUND_MS else 0f)
            turn.postScale(mask.width / 2f, mask.height / 2f)
            turn.postTranslate(mask.width / 2f, mask.height / 2f)
            light.setLocalMatrix(turn)
            paint.alpha = (255 * brightness).roundToInt()
            canvas.save()
            canvas.scale(width / mask.width.toFloat(), height / mask.height.toFloat())
            canvas.drawBitmap(mask, 0f, 0f, paint)
            canvas.restore()
        }

        when {
            now >= fadesAt && brightness == 0f -> post(leave)
            isMoving -> postInvalidateOnAnimation()
            fadesAt != NEVER -> postInvalidateDelayed(fadesAt - now)
        }
    }

    private fun brightnessAt(now: Long): Float {
        val risen = min(1f, brightnessBefore + (now - litAt) / RISE_MS)
        val left = if (now < fadesAt) 1f else max(0f, 1f - (now - fadesAt) / FADE_MS)
        // Slowing down towards both ends.
        return risen * left * left * (3 - 2 * left)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val radii = radiiOf(insets)
        if (!radii.contentEquals(corners)) {
            corners = radii
            if (width > 0 && height > 0) mask = drawMask()
            invalidate()
        }
        return insets
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        mask = if (width > 0 && height > 0) drawMask() else null
    }

    /** The radii of the display's corners as a path takes them: twice for each, clockwise from the top left. */
    private fun radiiOf(insets: WindowInsets) = FloatArray(8) {
        val radius = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            insets.getRoundedCorner(CORNERS[it / 2])?.radius ?: 0
        } else {
            0
        }
        radius.toFloat()
    }

    /** The light without its colours: full at the edge, and less with each step inwards. One pixel for each dp is enough. */
    private fun drawMask(): Bitmap {
        val mask = Bitmap.createBitmap(
            max(1, (width / density).roundToInt()),
            max(1, (height / density).roundToInt()),
            Bitmap.Config.ALPHA_8,
        )
        // Where the corners are square, or not known, the light still goes around them in a curve.
        val radii = FloatArray(8) { max(corners[it] / density, REACH_DP.toFloat()) }
        val edge = Path().apply {
            addRoundRect(0f, 0f, mask.width.toFloat(), mask.height.toFloat(), radii, Path.Direction.CW)
        }
        val canvas = Canvas(mask)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG)

        val outside = Path(edge).apply { fillType = Path.FillType.INVERSE_WINDING }
        brush.alpha = 255
        canvas.drawPath(outside, brush)

        // Strokes along the edge, each narrower than the one before, that add up to the light wanted at every depth.
        brush.style = Paint.Style.STROKE
        var before = 0f
        for (depth in REACH_DP downTo 1) {
            val wanted = lightAt(depth - 0.5f)
            brush.alpha = (255 * (wanted - before) / (1 - before)).roundToInt()
            brush.strokeWidth = 2f * depth
            canvas.drawPath(edge, brush)
            before = wanted
        }
        return mask
    }

    /**
     * The colours all around a point. Drawn once like the mask, as graphics chips leave out some pixels along the line
     * where such a gradient begins and ends.
     */
    internal fun drawWheel(): Bitmap {
        val wheel = Bitmap.createBitmap(WHEEL_PX, WHEEL_PX, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { shader = SweepGradient(WHEEL_PX / 2f, WHEEL_PX / 2f, COLORS, null) }
        Canvas(wheel).drawPaint(paint)
        return wheel
    }

    /** From 1 at the edge to 0 where the light ends: bright and narrow, in a wide and faint shine. */
    private fun lightAt(depth: Float): Float {
        val rest = 1 - depth / REACH_DP
        return rest * (0.5f * exp(-depth / 4f) + 0.5f * exp(-depth / 13f))
    }

    private companion object {
        const val REACH_DP = 32
        const val SHORTEST_MS = 700L
        const val RISE_MS = 250f
        const val FADE_MS = 500f
        const val ROUND_MS = 7000L
        const val NEVER = Long.MAX_VALUE
        const val WHEEL_PX = 256

        /** How far it goes from its middle, if the display goes from -1 to 1. Turned, that has its corners at 1.41. */
        const val WHEEL_REACH = 1.5f

        /** Around the display once: two bright mints, with the green of the logo and a hint of blue in between. */
        val COLORS = intArrayOf(
            0xFFB4FBD0.toInt(),
            0xFF74DB9C.toInt(),
            0xF246AE6E.toInt(),
            0xCC2F8A96.toInt(),
            0xE63F9D63.toInt(),
            0xFF96F0B8.toInt(),
            0xF75CC485.toInt(),
            0xD93F9D63.toInt(),
            0xE63F9D63.toInt(),
            0xFFB4FBD0.toInt(),
        )

        val CORNERS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            intArrayOf(
                RoundedCorner.POSITION_TOP_LEFT,
                RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_RIGHT,
                RoundedCorner.POSITION_BOTTOM_LEFT,
            )
        } else {
            IntArray(4)
        }
    }
}
