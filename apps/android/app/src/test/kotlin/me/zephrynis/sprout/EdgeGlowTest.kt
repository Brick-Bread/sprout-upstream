package me.zephrynis.sprout

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class EdgeGlowTest {
    private lateinit var glow: EdgeGlow
    private lateinit var picture: Bitmap

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        glow = EdgeGlow(activity).apply { visibility = View.GONE }
        activity.setContentView(glow)
        // Comes to its size before anything is drawn, as it does in the app.
        shadowOf(Looper.getMainLooper()).idle()
        lay(1233, 2742)
    }

    @After
    fun tearDown() {
        animate(true)
    }

    private fun lay(width: Int, height: Int) {
        glow.layout(0, 0, width, height)
        picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    /** What someone does who turns off animations in Android's settings. */
    private fun animate(isOn: Boolean) {
        val scale = ClassParameter.from(Float::class.java, if (isOn) 1f else 0f)
        ReflectionHelpers.callStaticMethod<Any?>(ValueAnimator::class.java, "setDurationScale", scale)
    }

    /** Draws the frame that is due after some time, and says how bright the light is. */
    private fun frameAfter(ms: Long): Float {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        picture.eraseColor(Color.TRANSPARENT)
        if (glow.visibility == View.VISIBLE) glow.draw(Canvas(picture))
        shadowOf(Looper.getMainLooper()).idle()
        return glow.brightness
    }

    private fun lightAt(x: Int, y: Int) = Color.alpha(picture.getPixel(x, y))

    /** Down the left edge. */
    private fun colours() = List(picture.height) { picture.getPixel(0, it) }

    /** Starts it, and lets it rise. */
    private fun shine() {
        glow.begin()
        frameAfter(0)
        frameAfter(300)
    }

    @Test
    fun `has light all around, also where its colours begin and end`() {
        val wheel = glow.drawWheel()
        val pixels = IntArray(wheel.width * wheel.height).also { wheel.getPixels(it, 0, wheel.width, 0, 0, wheel.width, wheel.height) }
        assertTrue(pixels.all { Color.alpha(it) >= 0xCC })
    }

    @Test
    fun `lights up all four edges, in landscape too`() {
        for ((width, height) in listOf(1233 to 2742, 2742 to 1233)) {
            lay(width, height)
            shine()
            for ((x, y) in listOf(0 to height / 2, width - 1 to height / 2, width / 2 to 0, width / 2 to height - 1)) {
                assertTrue(lightAt(x, y) > 120)
            }
            val inwards = (0..30).map { lightAt(it * 3, height / 2) }
            assertEquals(inwards.sortedDescending(), inwards)
            assertEquals(0, inwards.last())
            assertEquals(0, lightAt(width / 2, height / 2))
        }
    }

    @Test
    fun `follows the corners of the display`() {
        animate(false)
        shine()
        val (changed, unchanged) = lightAt(60, 60) to lightAt(1233 - 61, 60)
        val insets = WindowInsets.Builder()
            .setRoundedCorner(RoundedCorner.POSITION_TOP_LEFT, RoundedCorner(RoundedCorner.POSITION_TOP_LEFT, 180, 180, 180))
            .build()
        glow.onApplyWindowInsets(insets)
        frameAfter(0)
        assertTrue(lightAt(60, 60) > 2 * changed)
        assertEquals(unchanged, lightAt(1233 - 61, 60))
    }

    @Test
    fun `fades softly once the page is there, and then stops`() {
        shine()
        assertEquals(1f, frameAfter(2000))
        glow.end()
        assertEquals(1f, frameAfter(0))
        val fading = List(10) { frameAfter(50) }
        assertEquals(fading.sortedDescending(), fading)
        assertTrue(fading[0] in 0.5f..0.99f)
        assertEquals(0f, fading.last())
        assertStopped()
    }

    @Test
    fun `is never only a flicker, however fast the page is`() {
        glow.begin()
        glow.end()
        frameAfter(0)
        assertEquals(1f, frameAfter(700))
        assertTrue(frameAfter(250) in 0.4f..0.6f)
        assertEquals(0f, frameAfter(250))
        assertStopped()
    }

    @Test
    fun `counts from the first frame, which may come late`() {
        glow.begin()
        glow.end()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        frameAfter(0)
        assertEquals(1f, frameAfter(600))
    }

    @Test
    fun `comes back from where it was`() {
        shine()
        frameAfter(1000)
        glow.end()
        frameAfter(0)
        val fading = frameAfter(250)
        glow.begin()
        assertEquals(fading, frameAfter(0))
        assertEquals(1f, frameAfter(250))
    }

    @Test
    fun `stands still and leaves at once without animations`() {
        animate(false)
        glow.begin()
        assertEquals(1f, frameAfter(0))
        val before = colours()
        frameAfter(600)
        assertEquals(before, colours())
        glow.end()
        assertEquals(1f, frameAfter(50))
        assertEquals(0f, frameAfter(100))
        assertStopped()
    }

    @Test
    fun `travels around otherwise`() {
        shine()
        val before = colours()
        frameAfter(500)
        assertNotEquals(before, colours())
    }

    private fun assertStopped() {
        assertEquals(View.GONE, glow.visibility)
        assertTrue(shadowOf(Looper.getMainLooper()).isIdle)
    }
}
