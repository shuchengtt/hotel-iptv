package com.example.iptv.legacy.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class HomeViewModel {
    private final String hotelName;
    private final String welcomeTitle;
    private final String description;
    private final String statusLine;
    private final List<String> galleryUrls;

    public HomeViewModel(String hotelName, String welcomeTitle, String description,
                         String statusLine, List<String> galleryUrls) {
        this.hotelName = hotelName;
        this.welcomeTitle = welcomeTitle;
        this.description = description;
        this.statusLine = statusLine;
        this.galleryUrls = Collections.unmodifiableList(new ArrayList<String>(galleryUrls));
    }

    public String getHotelName() { return hotelName; }
    public String getWelcomeTitle() { return welcomeTitle; }
    public String getDescription() { return description; }
    public String getStatusLine() { return statusLine; }
    public List<String> getGalleryUrls() { return galleryUrls; }
}
