package com.example.iptv.legacy.model;

public final class WeatherData {
    private final boolean available;
    private final String city;
    private final String condition;
    private final Double temperatureC;
    private final String observedAt;
    private final boolean stale;

    public WeatherData(boolean available, String city, String condition, Double temperatureC,
                       String observedAt, boolean stale) {
        this.available = available;
        this.city = city;
        this.condition = condition;
        this.temperatureC = temperatureC;
        this.observedAt = observedAt;
        this.stale = stale;
    }

    public boolean isAvailable() { return available; }
    public String getCity() { return city; }
    public String getCondition() { return condition; }
    public Double getTemperatureC() { return temperatureC; }
    public String getObservedAt() { return observedAt; }
    public boolean isStale() { return stale; }
}
