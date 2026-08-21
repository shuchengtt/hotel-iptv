package com.example.iptv.legacy.player;

public final class NumericChannelEntry {
    private final long timeoutMillis;
    private Integer pendingNumber;
    private long lastInputAt;

    public NumericChannelEntry(long timeoutMillis) {
        if (timeoutMillis <= 0L) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        this.timeoutMillis = timeoutMillis;
    }

    public void push(int digit, long nowMillis) {
        if (digit < 0 || digit > 9) {
            throw new IllegalArgumentException("digit must be between 0 and 9");
        }
        if (pendingNumber == null || nowMillis - lastInputAt >= timeoutMillis) {
            pendingNumber = Integer.valueOf(digit);
        } else {
            int current = pendingNumber.intValue();
            pendingNumber = current >= 100
                    ? Integer.valueOf(digit)
                    : Integer.valueOf(current * 10 + digit);
        }
        lastInputAt = nowMillis;
    }

    public Integer commitIfDue(long nowMillis) {
        if (pendingNumber == null || nowMillis - lastInputAt < timeoutMillis) {
            return null;
        }
        Integer result = pendingNumber;
        pendingNumber = null;
        return result;
    }

    public Integer getPendingNumber() {
        return pendingNumber;
    }

    public void clear() {
        pendingNumber = null;
    }
}
