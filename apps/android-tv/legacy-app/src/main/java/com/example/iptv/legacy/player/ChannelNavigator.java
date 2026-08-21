package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.Channel;

import java.util.List;

public final class ChannelNavigator {
    private ChannelNavigator() {
    }

    public static int next(int currentIndex, int size) {
        if (size <= 0) {
            return -1;
        }
        return (currentIndex + 1 + size) % size;
    }

    public static int previous(int currentIndex, int size) {
        if (size <= 0) {
            return -1;
        }
        return (currentIndex - 1 + size) % size;
    }

    public static int indexForNumber(List<Channel> channels, int number) {
        for (int index = 0; index < channels.size(); index++) {
            if (channels.get(index).getNumber() == number) {
                return index;
            }
        }
        return -1;
    }
}
