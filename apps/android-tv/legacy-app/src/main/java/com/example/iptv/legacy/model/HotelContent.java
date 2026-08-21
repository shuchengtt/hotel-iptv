package com.example.iptv.legacy.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class HotelContent {
    private final String name;
    private final String welcomeMessage;
    private final String description;
    private final String phone;
    private final String address;
    private final String logoUrl;
    private final List<String> galleryUrls;

    public HotelContent(String name, String welcomeMessage, String description, String phone,
                        String address, String logoUrl, List<String> galleryUrls) {
        this.name = name;
        this.welcomeMessage = welcomeMessage;
        this.description = description;
        this.phone = phone;
        this.address = address;
        this.logoUrl = logoUrl;
        this.galleryUrls = Collections.unmodifiableList(new ArrayList<String>(galleryUrls));
    }

    public String getName() { return name; }
    public String getWelcomeMessage() { return welcomeMessage; }
    public String getDescription() { return description; }
    public String getPhone() { return phone; }
    public String getAddress() { return address; }
    public String getLogoUrl() { return logoUrl; }
    public List<String> getGalleryUrls() { return galleryUrls; }
}
