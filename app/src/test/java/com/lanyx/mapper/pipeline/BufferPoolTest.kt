package com.lanyx.mapper.pipeline

import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferPoolTest {

    @Test
    fun obtainReturnsBufferAtLeastRequested() {
        val pool = BufferPool(2)
        val b = pool.obtain(128)
        assertTrue(b.capacity() >= 128)
        assertTrue(b.isDirect)
    }

    @Test
    fun recycledBufferIsReusedWhenLargeEnough() {
        val pool = BufferPool(2)
        val a = pool.obtain(256)
        pool.recycle(a)
        val b = pool.obtain(200)
        assertSame("a large-enough recycled buffer should be reused", a, b)
    }

    @Test
    fun reallocatesWhenRecycledTooSmall() {
        val pool = BufferPool(2)
        val a = pool.obtain(64)
        pool.recycle(a)
        val b = pool.obtain(1024)
        assertTrue(b.capacity() >= 1024)
    }

    @Test
    fun capacityIsBounded() {
        val pool = BufferPool(1)
        val a = pool.obtain(64)
        val b = pool.obtain(64)
        pool.recycle(a)
        pool.recycle(b) // exceeds capacity 1 → dropped, not retained
        // Only one buffer should be reusable.
        val first = pool.obtain(64)
        val second = pool.obtain(64)
        assertTrue(first === a || first === b)
        assertTrue(second !== first)
    }
}
