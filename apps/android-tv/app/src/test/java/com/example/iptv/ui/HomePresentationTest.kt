package com.example.iptv.ui

import com.example.iptv.data.WeatherState
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomePresentationTest {
    @Test
    fun `carousel wraps and single image stays fixed`() {
        assertEquals(1, nextCarouselIndex(0, 3))
        assertEquals(0, nextCarouselIndex(2, 3))
        assertEquals(0, nextCarouselIndex(0, 1))
        assertEquals(0, nextCarouselIndex(0, 0))
    }

    @Test
    fun `temperature rounds for television display`() {
        assertEquals("10\u2103", formatTemperature(9.6))
        assertEquals("-3\u2103", formatTemperature(-2.6))
    }

    @Test
    fun `time uses fixed hour minute format`() {
        assertEquals("09:05", formatHomeTime(LocalTime.of(9, 5)))
    }

    @Test
    fun `ready weather maps city condition and rounded temperature`() {
        assertEquals(
            "南阳 | 多云 10\u2103",
            formatHomeWeather(WeatherState.Ready("南阳", "多云", 9.6, null, false)),
        )
    }

    @Test
    fun `unavailable weather uses the home fallback label`() {
        assertEquals("天气暂不可用", formatHomeWeather(WeatherState.Loading))
        assertEquals("天气暂不可用", formatHomeWeather(WeatherState.Unavailable))
    }

    @Test
    fun `blank hotel description is omitted from the home presentation`() {
        assertNull(homeDescriptionOrNull("   \n"))
        assertEquals("酒店简介", homeDescriptionOrNull("酒店简介"))
    }
}
