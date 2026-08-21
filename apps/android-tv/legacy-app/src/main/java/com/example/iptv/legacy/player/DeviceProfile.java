package com.example.iptv.legacy.player;

public final class DeviceProfile {
    private final String manufacturer;
    private final String model;
    private final String hardware;
    private final String board;
    private final String cpuAbi;
    private final int apiLevel;

    public DeviceProfile(String manufacturer, String model, String hardware, String board,
                         String cpuAbi, int apiLevel) {
        this.manufacturer = manufacturer;
        this.model = model;
        this.hardware = hardware;
        this.board = board;
        this.cpuAbi = cpuAbi;
        this.apiLevel = apiLevel;
    }

    public String getManufacturer() { return manufacturer; }
    public String getModel() { return model; }
    public String getHardware() { return hardware; }
    public String getBoard() { return board; }
    public String getCpuAbi() { return cpuAbi; }
    public int getApiLevel() { return apiLevel; }
}
