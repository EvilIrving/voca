package com.voca.speaker.data.db

import android.app.Application
import android.content.ContextWrapper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 统一 Room 入口的迁移链连续性、应用上下文单实例与多线程并发安全性验证。
 */
@RunWith(RobolectricTestRunner::class)
class VocaDbTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        VocaDb.resetForTest()
        app = RuntimeEnvironment.getApplication()
    }

    @After
    fun tearDown() {
        VocaDb.resetForTest()
    }

    @Test
    fun `迁移链从一版连续覆盖到当前数据库版本`() {
        val db = VocaDb.open(app)
        val actualVersion = db.openHelper.readableDatabase.version

        assertTrue("当前库版本应至少为 9，实际 $actualVersion", actualVersion >= 9)
        assertEquals(
            "每升一版必须有一条对应迁移",
            actualVersion - 1,
            VocaDb.Migrations.size,
        )
        VocaDb.Migrations.forEachIndexed { index, migration ->
            val expectedStart = index + 1
            val expectedEnd = index + 2
            assertEquals("第 ${index + 1} 条迁移起点错位", expectedStart, migration.startVersion)
            assertEquals("第 ${index + 1} 条迁移终点错位", expectedEnd, migration.endVersion)
        }
    }

    @Test
    fun `重复打开与包装上下文共享同一进程单实例`() {
        val first = VocaDb.open(app)
        val second = VocaDb.open(app)
        val wrapped = VocaDb.open(ContextWrapper(app))

        assertSame(first, second)
        assertSame(first, wrapped)
    }

    @Test
    fun `多线程并发打开只构造一个数据库实例`() {
        val threads = 8
        val gate = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val instances = CopyOnWriteArrayList<VocaDatabase>()

        repeat(threads) {
            Thread {
                try {
                    gate.await(5, TimeUnit.SECONDS)
                    instances.add(VocaDb.open(ContextWrapper(app)))
                } finally {
                    done.countDown()
                }
            }.start()
        }

        gate.countDown()
        assertTrue("并发线程未在超时内完成", done.await(5, TimeUnit.SECONDS))
        assertEquals(threads, instances.size)
        val expected = instances.first()
        instances.forEach { actual -> assertSame(expected, actual) }
    }
}
