package com.example.iptv.legacy.data;

import java.net.URI;
import java.util.Locale;

public final class ServerAddress {
    private ServerAddress() {
    }

    public static String normalize(String input) {
        String trimmed = input == null ? "" : input.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.length() == 0) {
            throw new IllegalArgumentException("请输入服务器地址");
        }

        final URI uri;
        try {
            uri = new URI(trimmed);
        } catch (Exception error) {
            throw new IllegalArgumentException("服务器地址格式不正确");
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("服务器地址仅支持 HTTP 或 HTTPS");
        }
        String host = uri.getHost();
        if (host == null || host.trim().length() == 0) {
            throw new IllegalArgumentException("服务器地址必须包含主机名或 IP");
        }
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("服务器地址不能包含账号、参数或片段");
        }
        String path = uri.getPath();
        if (path != null && path.length() > 0 && !"/".equals(path)) {
            throw new IllegalArgumentException("请输入服务器根地址，不要附加接口路径");
        }
        try {
            return new URI(
                    scheme.toLowerCase(Locale.US),
                    null,
                    host.toLowerCase(Locale.US),
                    uri.getPort(),
                    null,
                    null,
                    null
            ).toString();
        } catch (Exception error) {
            throw new IllegalArgumentException("服务器地址格式不正确");
        }
    }
}
