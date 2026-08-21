package com.example.iptv.legacy.ui;

import com.example.iptv.legacy.model.HotelContent;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.WeatherData;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public final class HomePresenter {
    private final TimeZone timeZone;

    public HomePresenter() {
        this(TimeZone.getDefault());
    }

    public HomePresenter(TimeZone timeZone) {
        this.timeZone = timeZone;
    }

    public HomeViewModel present(PublishedConfig config, WeatherData weather, long nowMillis) {
        HotelContent hotel = config.getHotel();
        String hotelName = hotel == null || isBlank(hotel.getName())
                ? "酒店 IPTV" : hotel.getName();
        String welcome = hotel == null || isBlank(hotel.getWelcomeMessage())
                ? "欢迎入住" : hotel.getWelcomeMessage();
        String description = hotel == null ? "" : hotel.getDescription();
        SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm", Locale.CHINA);
        clockFormat.setTimeZone(timeZone);
        String clock = clockFormat.format(new Date(nowMillis));
        String status = clock;
        if (weather != null && weather.isAvailable()
                && !isBlank(weather.getCity()) && !isBlank(weather.getCondition())
                && weather.getTemperatureC() != null) {
            DecimalFormat temperature = new DecimalFormat(
                    "0.#", DecimalFormatSymbols.getInstance(Locale.US));
            status = weather.getCity() + " | " + weather.getCondition() + " "
                    + temperature.format(weather.getTemperatureC().doubleValue())
                    + "°C | " + clock;
        }
        return new HomeViewModel(
                hotelName,
                welcome,
                description == null ? "" : description,
                status,
                hotel == null ? Collections.<String>emptyList() : hotel.getGalleryUrls()
        );
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().length() == 0;
    }
}
