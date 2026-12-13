package com.camring

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import com.camring.data.LocalMedia
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SeedCheckTest {
    @Test
    fun seeded_files_decode() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        DemoSeeder.seedIfEmpty(ctx)
        val files = LocalMedia.dir(ctx).listFiles()?.toList().orEmpty()
        println("DIR=" + LocalMedia.dir(ctx).absolutePath)
        files.forEach { f ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, o)
            println("FILE ${f.name} len=${f.length()} ${o.outWidth}x${o.outHeight}")
        }
        println("ITEMS=" + LocalMedia.list(ctx).size)
        assertTrue(files.isNotEmpty())
    }
}
