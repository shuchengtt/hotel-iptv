package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.Channel;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class ChannelNavigatorTest {
    @Test
    public void wrapsAtBothEnds() {
        assertEquals(9, ChannelNavigator.previous(0, 10));
        assertEquals(0, ChannelNavigator.next(9, 10));
        assertEquals(1, ChannelNavigator.next(0, 10));
    }

    @Test
    public void findsChannelByPublishedNumber() {
        List<Channel> channels = Arrays.asList(
                channel("cctv1", 1), channel("cctv5", 5), channel("cctv10", 10));

        assertEquals(2, ChannelNavigator.indexForNumber(channels, 10));
        assertEquals(-1, ChannelNavigator.indexForNumber(channels, 3));
    }

    private static Channel channel(String id, int number) {
        return new Channel(id, number, id, id, number, null,
                "rtsp://host/" + id, null);
    }
}
