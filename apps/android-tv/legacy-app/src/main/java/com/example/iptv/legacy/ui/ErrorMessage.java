package com.example.iptv.legacy.ui;

public final class ErrorMessage {
    private ErrorMessage() {
    }

    public static String forFailure(Failure failure) {
        if (failure == Failure.NETWORK) {
            return "NET-01 无法连接服务器，请检查网络和地址";
        }
        if (failure == Failure.REGISTRATION) {
            return "REG-01 终端注册失败，请检查服务器后重试";
        }
        if (failure == Failure.CONFIGURATION) {
            return "CFG-01 发布配置暂时不可用";
        }
        return "APP-01 系统暂时不可用，请稍后重试";
    }

    public static String fromCode(String code, String ignoredTechnicalMessage) {
        if ("NET-01".equals(code)) {
            return forFailure(Failure.NETWORK);
        }
        if ("REG-01".equals(code)) {
            return forFailure(Failure.REGISTRATION);
        }
        if ("CFG-01".equals(code)) {
            return forFailure(Failure.CONFIGURATION);
        }
        return forFailure(Failure.UNKNOWN);
    }
}
