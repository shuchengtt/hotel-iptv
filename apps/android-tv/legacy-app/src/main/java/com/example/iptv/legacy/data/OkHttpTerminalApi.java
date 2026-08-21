package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;
import com.example.iptv.legacy.player.PlaybackDiagnostic;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class OkHttpTerminalApi implements TerminalApi {
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private final OkHttpClient client;

    public OkHttpTerminalApi() {
        this(new OkHttpClient.Builder()
                .connectTimeout(8L, TimeUnit.SECONDS)
                .readTimeout(12L, TimeUnit.SECONDS)
                .build());
    }

    public OkHttpTerminalApi(OkHttpClient client) {
        this.client = client;
    }

    @Override
    public TerminalCredentials register(String serverUrl, String installationId,
                                        String appVersion) throws TerminalApiException {
        JSONObject json = new JSONObject();
        try {
            json.put("installation_id", installationId);
            json.put("app_version", appVersion);
        } catch (JSONException error) {
            throw invalidRegistration("无法生成终端注册请求", error);
        }
        Request request = new Request.Builder()
                .url(url(serverUrl, "/api/v1/terminal/register"))
                .post(RequestBody.create(JSON, json.toString()))
                .build();
        Response response = execute(request);
        try {
            requireSuccessful(response, "终端注册失败");
            JSONObject body = new JSONObject(bodyText(response));
            String deviceId = body.optString("device_id", "");
            String token = body.isNull("token") ? null : body.optString("token", null);
            if (isBlank(deviceId) || isBlank(token)) {
                throw invalidRegistration(
                        "该安装已注册但本机缺少令牌，请在管理端删除此终端后重试", null);
            }
            return new TerminalCredentials(deviceId, token);
        } catch (JSONException error) {
            throw invalidRegistration("服务器返回的注册信息无效", error);
        } finally {
            response.close();
        }
    }

    @Override
    public ConfigResponse fetchConfig(String serverUrl, TerminalCredentials credentials,
                                      String etag) throws TerminalApiException {
        Request.Builder builder = authorizedRequest(
                serverUrl, credentials, "/api/v1/terminal/config").get();
        if (!isBlank(etag)) {
            builder.header("If-None-Match", etag);
        }
        Response response = execute(builder.build());
        try {
            if (response.code() == 304) {
                return ConfigResponse.notModified();
            }
            requireSuccessful(response, "获取配置失败");
            String body = bodyText(response);
            String responseEtag = response.header("ETag");
            if (isBlank(body) || isBlank(responseEtag)) {
                throw new TerminalApiException("CFG-01", "服务器返回的发布配置不完整");
            }
            return ConfigResponse.updated(body, responseEtag);
        } finally {
            response.close();
        }
    }

    @Override
    public void heartbeat(String serverUrl, TerminalCredentials credentials,
                          String androidVersion, String appVersion, String currentChannelId,
                          Long configurationVersion) throws TerminalApiException {
        JSONObject json = new JSONObject();
        try {
            json.put("android_version", androidVersion);
            json.put("app_version", appVersion);
            json.put("current_channel_id",
                    currentChannelId == null ? JSONObject.NULL : currentChannelId);
            json.put("configuration_version",
                    configurationVersion == null ? JSONObject.NULL : configurationVersion);
        } catch (JSONException error) {
            throw new TerminalApiException("CFG-01", "无法生成终端心跳请求", error);
        }
        Request request = authorizedRequest(
                serverUrl, credentials, "/api/v1/terminal/heartbeat")
                .post(RequestBody.create(JSON, json.toString()))
                .build();
        Response response = execute(request);
        try {
            requireSuccessful(response, "终端心跳失败");
        } finally {
            response.close();
        }
    }

    @Override
    public WeatherData fetchWeather(String serverUrl, TerminalCredentials credentials)
            throws TerminalApiException {
        Request request = authorizedRequest(
                serverUrl, credentials, "/api/v1/terminal/weather").get().build();
        Response response = execute(request);
        try {
            requireSuccessful(response, "获取天气失败");
            JSONObject body = new JSONObject(bodyText(response));
            boolean available = body.optBoolean("available", false);
            String city = nullableText(body, "city");
            String condition = nullableText(body, "weatherText");
            Double temperature = body.isNull("temperatureC")
                    ? null : Double.valueOf(body.getDouble("temperatureC"));
            String observedAt = nullableText(body, "observedAt");
            boolean stale = body.optBoolean("stale", false);
            if (available && (isBlank(city) || isBlank(condition) || temperature == null)) {
                throw new TerminalApiException("CFG-01", "服务器返回的天气信息不完整");
            }
            return new WeatherData(
                    available, city, condition, temperature, observedAt, stale);
        } catch (JSONException error) {
            throw new TerminalApiException("CFG-01", "服务器返回的天气信息无效", error);
        } finally {
            response.close();
        }
    }

    @Override
    public void reportPlaybackDiagnostic(String serverUrl, TerminalCredentials credentials,
                                         PlaybackDiagnostic diagnostic)
            throws TerminalApiException {
        final JSONObject json;
        try {
            json = diagnostic.toJson();
        } catch (JSONException error) {
            throw new TerminalApiException("PLY-01", "无法生成播放诊断请求", error);
        }
        Request request = authorizedRequest(
                serverUrl, credentials, "/api/v1/terminal/playback-diagnostics")
                .post(RequestBody.create(JSON, json.toString()))
                .build();
        Response response = execute(request);
        try {
            requireSuccessful(response, "上报播放诊断失败");
        } finally {
            response.close();
        }
    }

    private Request.Builder authorizedRequest(String serverUrl, TerminalCredentials credentials,
                                              String path) throws TerminalApiException {
        return new Request.Builder()
                .url(url(serverUrl, path))
                .header("Authorization", "Bearer " + credentials.getToken())
                .header("X-Device-Id", credentials.getDeviceId());
    }

    private static String url(String serverUrl, String path) throws TerminalApiException {
        try {
            return ServerAddress.normalize(serverUrl) + path;
        } catch (IllegalArgumentException error) {
            throw new TerminalApiException("CFG-01", error.getMessage(), error);
        }
    }

    private Response execute(Request request) throws TerminalApiException {
        try {
            return client.newCall(request).execute();
        } catch (IOException error) {
            throw new TerminalApiException(
                    "NET-01", "无法连接服务器，请检查网络和地址", error);
        }
    }

    private static void requireSuccessful(Response response, String action)
            throws TerminalApiException {
        if (response.code() == 401 || response.code() == 403) {
            throw new TerminalApiException("AUTH-01", action + "，终端凭据已失效");
        }
        if (response.code() == 404) {
            throw new TerminalApiException("TERM-01", action + "，终端注册记录不存在");
        }
        if (response.code() >= 500) {
            throw new TerminalApiException("NET-01", action + "，服务器暂时不可用");
        }
        if (!response.isSuccessful()) {
            throw new TerminalApiException(
                    "REG-01", action + "（HTTP " + response.code() + "）");
        }
    }

    private static String bodyText(Response response) throws TerminalApiException {
        ResponseBody body = response.body();
        if (body == null) {
            return "";
        }
        try {
            return body.string();
        } catch (IOException error) {
            throw new TerminalApiException("NET-01", "读取服务器响应失败", error);
        }
    }

    private static String nullableText(JSONObject value, String key) {
        if (value.isNull(key)) {
            return null;
        }
        String result = value.optString(key, null);
        return isBlank(result) ? null : result;
    }

    private static TerminalApiException invalidRegistration(String message, Throwable cause) {
        return new TerminalApiException("REG-01", message, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().length() == 0;
    }
}
