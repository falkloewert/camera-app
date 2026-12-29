package de.falkloewert.cameraapp.scan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SceneTest {
    @Test fun trainedWallCanBeReopened() {
        val args = InstrumentationRegistry.getArguments()
        val store = ScanStore(InstrumentationRegistry.getInstrumentation().targetContext.contentResolver)
        val w = 288
        val h = 162
        val frames = List(12) { index ->
            val x = (index - 6) * .1f
            val pose = LensPose(Point(x, 0f, 0f), Point(1f, 0f, 0f), Point(0f, 1f, 0f), Point(0f, 0f, 1f))
            val rgb = IntArray(w * h) { i ->
                val u = i % w + (x * 100).toInt()
                val v = i / w
                when {
                    u in 96..190 && v in 36..126 -> if (u in 106..180 && v in 46..116) 0x336dce else 0xffc35d
                    (u / 24 + v / 24) % 2 == 0 -> 0x3c725c
                    else -> 0x8db7a1
                }
            }
            Keyframe(pose, w, h, 200f, 200f, w / 2f, h / 2f, rgb, FloatArray(w * h) { 2f })
        }
        val fit = SplatTrainer()
        val start = System.nanoTime()
        val model = checkNotNull(fit.train(frames) { true })
        android.util.Log.i("SceneTest", "ms=${(System.nanoTime() - start) / 1000000} n=${model.splats.size} before=${fit.before} after=${fit.after}")
        assertTrue(fit.after < fit.before)
        val cloud = model.splats.filterIndexed { i, _ -> i % 8 == 0 }.map { it.point }
        val entry = store.save(cloud, model)
        try {
            assertEquals(cloud, store.load(entry.uri))
            assertEquals(model, store.scene(entry.uri).model)
        } finally {
            if (args.getString("sceneFixture") != "true") store.delete(entry)
        }
    }
}
