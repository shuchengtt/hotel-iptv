package com.example.iptv.legacy.data;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class ServerAddressTest {
    @Test
    public void normalizesServerRoot() {
        assertEquals("http://192.168.81.140:8080",
                ServerAddress.normalize(" HTTP://192.168.81.140:8080/ "));
        assertEquals("https://iptv.hotel.local",
                ServerAddress.normalize("https://IPTV.HOTEL.LOCAL"));
    }

    @Test
    public void rejectsApiPath() {
        assertInvalid("http://192.168.81.140:8080/api/v1",
                "请输入服务器根地址，不要附加接口路径");
    }

    @Test
    public void rejectsUnsupportedOrIncompleteAddresses() {
        assertInvalid("", "请输入服务器地址");
        assertInvalid("rtsp://192.168.81.140:8554", "服务器地址仅支持 HTTP 或 HTTPS");
        assertInvalid("http:///missing-host", "服务器地址必须包含主机名或 IP");
        assertInvalid("http://user@host:8080", "服务器地址不能包含账号、参数或片段");
        assertInvalid("http://host:8080?debug=1", "服务器地址不能包含账号、参数或片段");
    }

    private static void assertInvalid(String value, String message) {
        try {
            ServerAddress.normalize(value);
            fail("expected invalid server address");
        } catch (IllegalArgumentException error) {
            assertEquals(message, error.getMessage());
        }
    }
}
