package org.handancampus.app.life

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ParcelDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun syntheticPage(): Bitmap {
        val bitmap = Bitmap.createBitmap(1100, 780, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 46f }
        val lines = listOf("中通快递", "运单号: 770012345678", "取件码: 2-3-506", "",
            "圆通快递", "运单号: 880023456789", "取件码: 4-5-708")
        lines.forEachIndexed { i, s -> canvas.drawText(s, 55f, 90f + 90f * i, paint) }
        return bitmap
    }

    // Render only this empty pilot installation or the two synthetic parcels created by this test.
    private fun withParcelActivity(action: (ParcelDirectoryActivity) -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<ParcelDirectoryActivity>().single()
            action(activity)
        }
    }

    private fun capture(name: String) {
        withParcelActivity { activity ->
            val view = activity.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            File(activity.cacheDir, "parcel-test-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            image.recycle()
        }
    }

    private fun eventually(assertion: () -> Unit) {
        val deadline = System.currentTimeMillis() + 60000
        while (true) {
            try { assertion(); return } catch (e: Throwable) {
                if (System.currentTimeMillis() >= deadline) throw e
                Thread.sleep(250)
            }
        }
    }

    @Test fun offlineImageShareConfirmDetailsAndColdRead() {
        require(context.packageName == "org.handancampus.app.parcelpilot" && Build.VERSION.SDK_INT >= 29)
        // A physical tester's personal cache must never be replaced.
        require(ParcelLocalStore(context).read().isEmpty())
        val bitmap = syntheticPage()
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME,"parcel-qa-synthetic.png"); put(MediaStore.Images.Media.MIME_TYPE,"image/png") }))
        try {
            context.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val scene = ActivityScenario.launch<ParcelDirectoryActivity>(Intent(context, ParcelDirectoryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            scene.use {
                onView(withText("校园取件")).check(matches(isDisplayed()))
                capture("empty")
                onView(withContentDescription("设置")).perform(click())
                onView(withText("粘贴物流文本")).check(matches(isDisplayed()))
                capture("settings")
                pressBack()
            }
            val shared = Intent(Intent.ACTION_SEND).setClassName(context, "org.handancampus.app.life.ParcelShare")
                .setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // ActivityScenario matches the requested component; Android reports the target activity for an alias.
            // Send through the actual exported share alias, then observe its resumed native activity.
            context.startActivity(shared)
            try {
                eventually { onView(withText(org.hamcrest.Matchers.containsString("770012345678"))).check(matches(isDisplayed())) }
                onView(withText(org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("770012345678"), org.hamcrest.Matchers.containsString("2-3-506")))).perform(click())
                onView(withText(org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("880023456789"), org.hamcrest.Matchers.containsString("4-5-708")))).perform(click())
                onView(withText("保存所选")).perform(click())
                eventually { onView(withText("2-3-506")).check(matches(isDisplayed())) }
                capture("imported")
                onView(withText("2-3-506")).perform(click())
                onView(withText("包裹详情")).check(matches(isDisplayed()))
                pressBack()
                onView(withText("运输中")).perform(click())
                onView(withText("已完成")).perform(click())
                onView(withText("待取件")).perform(click())
            } finally {
                withParcelActivity { it.finish() }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            }
            ActivityScenario.launch(ParcelDirectoryActivity::class.java).use {
                eventually { onView(withText("2-3-506")).check(matches(isDisplayed())) }
                val records = ParcelLocalStore(context).read()
                assertEquals(2, records.size)
                assertEquals(setOf("770012345678", "880023456789"), records.map { row -> row.getString("trackingNumber") }.toSet())
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
            ParcelLocalStore(context).clear()
        }
    }
}
