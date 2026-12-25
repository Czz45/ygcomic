package com.yg.comic.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiuguangFallbackParticlesTest {
    @Test fun countMatchesOriginalBaseAndClampsForSmallScreens() {
        assertEquals(420, LiuguangFallbackParticles.countForArea(1080f, 1920f))
        assertEquals(420, LiuguangFallbackParticles.countForArea(1440f, 3200f))
        assertEquals(120, LiuguangFallbackParticles.countForArea(100f, 100f))
    }

    @Test fun particlesStayInUnitBoundsAndAreVisible() {
        val p = LiuguangFallbackParticles(256)
        repeat(120) { p.step(1 / 60f) }
        for (i in 0 until p.count) {
            assertTrue("x[$i]=${p.x(i)}", p.x(i) in 0f..1f)
            assertTrue("y[$i]=${p.y(i)}", p.y(i) in 0f..1f)
            assertTrue("r[$i]=${p.radius(i)}", p.radius(i) in 0.9f..3.0f)
            assertTrue("alpha[$i] 应始终可见", p.alpha(i, 1.25f) >= 0.22f)
        }
    }

    @Test fun sameSeedProducesDeterministicStars() {
        val a = LiuguangFallbackParticles(32, seed = 42L)
        val b = LiuguangFallbackParticles(32, seed = 42L)
        repeat(10) { a.step(1 / 60f); b.step(1 / 60f) }
        for (i in 0 until 32) {
            assertEquals(a.x(i), b.x(i), 0f)
            assertEquals(a.y(i), b.y(i), 0f)
        }
    }

    @Test fun stepClampsHugeDeltaAndWraps() {
        val p = LiuguangFallbackParticles(128)
        p.step(10f)
        for (i in 0 until p.count) {
            assertTrue(p.x(i) in 0f..1f && p.y(i) in 0f..1f)
        }
    }
}
