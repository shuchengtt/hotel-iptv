package com.example.iptv.legacy.ui;

import com.example.iptv.legacy.model.HotelContent;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.WeatherData;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;

public class HomePresenterTest {
    @Test
    public void homeUsesHotelCopyGalleryWeatherAndTime() throws Exception {
        HotelContent hotel = new HotelContent(
                "轻语测试酒店",
                "欢迎入住",
                "酒店图文介绍",
                "0377-12345678",
                "河南省南阳市",
                null,
                Arrays.asList("http://host/lobby.jpg", "http://host/room.jpg")
        );
        PublishedConfig config = new PublishedConfig(
                1L, "etag", "server-time", hotel,
                Collections.emptyList(), Collections.emptyList());
        WeatherData weather = new WeatherData(
                true, "南阳", "多云", Double.valueOf(10.0), "observed", false);
        long fixedTime = IsoTimeParser.parseMillis("2026-08-21T11:25:00+08:00");

        HomeViewModel value = new HomePresenter(TimeZone.getTimeZone("Asia/Shanghai"))
                .present(config, weather, fixedTime);

        assertEquals("轻语测试酒店", value.getHotelName());
        assertEquals("欢迎入住", value.getWelcomeTitle());
        assertEquals("酒店图文介绍", value.getDescription());
        assertEquals("南阳 | 多云 10°C | 11:25", value.getStatusLine());
        assertEquals(hotel.getGalleryUrls(), value.getGalleryUrls());
    }

    @Test
    public void unavailableWeatherStillShowsRealtimeClock() throws Exception {
        PublishedConfig config = new PublishedConfig(
                1L, "etag", "server-time", null,
                Collections.emptyList(), Collections.emptyList());
        long fixedTime = IsoTimeParser.parseMillis("2026-08-21T11:25:00+08:00");

        HomeViewModel value = new HomePresenter(TimeZone.getTimeZone("Asia/Shanghai"))
                .present(config, null, fixedTime);

        assertEquals("酒店 IPTV", value.getHotelName());
        assertEquals("欢迎入住", value.getWelcomeTitle());
        assertEquals("11:25", value.getStatusLine());
    }
}
