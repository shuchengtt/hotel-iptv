package com.example.iptv.legacy.ui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ErrorMessageTest {
    @Test
    public void failuresUseStableUserFacingCodes() {
        assertEquals("NET-01 无法连接服务器，请检查网络和地址",
                ErrorMessage.forFailure(Failure.NETWORK));
        assertEquals("REG-01 终端注册失败，请检查服务器后重试",
                ErrorMessage.forFailure(Failure.REGISTRATION));
        assertEquals("CFG-01 发布配置暂时不可用",
                ErrorMessage.forFailure(Failure.CONFIGURATION));
    }

    @Test
    public void serverDetailsNeverReachUserFacingText() {
        String message = ErrorMessage.fromCode(
                "NET-01", "failed with Bearer secret-token at java.net.Socket.connect");

        assertEquals("NET-01 无法连接服务器，请检查网络和地址", message);
        assertFalse(message.contains("secret-token"));
        assertFalse(message.contains("java.net"));
    }

    @Test
    public void unknownFailureHasNonTechnicalFallback() {
        assertEquals("APP-01 系统暂时不可用，请稍后重试",
                ErrorMessage.fromCode(null, "NullPointerException"));
    }
}
