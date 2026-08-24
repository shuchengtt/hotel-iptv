package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;
import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;
import com.example.iptv.legacy.player.PlaybackDiagnostic;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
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
    public CatchupRange.Availability fetchCatchupRanges(String serverUrl,
                                                         TerminalCredentials credentials,
                                                         String channelId) throws TerminalApiException {
        Request request = authorizedRequest(serverUrl, credentials,
                catchupPath(channelId, "ranges")).get().build();
        Response response = execute(request);
        try {
            requireCatchupSuccessful(response, "获取回看时间段失败");
            JSONObject body = new JSONObject(bodyText(response));
            String responseChannel = body.getString("channel_id");
            long windowStart = parseTime(body.getString("window_start"));
            long windowEnd = parseTime(body.getString("window_end"));
            Long earliest = nullableTime(body, "earliest");
            Long latest = nullableTime(body, "latest");
            List<CatchupRange> ranges = parseRanges(body.getJSONArray("ranges"));
            List<CatchupRange> gaps = parseRanges(body.getJSONArray("gaps"));
            String status = body.getString("status");
            if (!"available".equals(status) && !"empty".equals(status)) throw new JSONException("未知回看状态");
            return new CatchupRange.Availability(responseChannel, windowStart, windowEnd,
                    earliest, latest, ranges, gaps, "available".equals(status));
        } catch (JSONException error) {
            throw malformed("服务器返回的回看时间段无效", error);
        } catch (IllegalArgumentException error) {
            throw malformed("服务器返回的回看时间段无效", error);
        } finally {
            response.close();
        }
    }

    @Override
    public CatchupManifest fetchCatchupManifest(String serverUrl, TerminalCredentials credentials,
                                                String channelId, long startEpochMs)
            throws TerminalApiException {
        String path = catchupPath(channelId, "manifest") + "?start=" + formatTime(startEpochMs);
        Request request = authorizedRequest(serverUrl, credentials, path).get().build();
        Response response = execute(request);
        try {
            requireCatchupSuccessful(response, "获取回看清单失败");
            JSONObject body = new JSONObject(bodyText(response));
            List<CatchupManifest.Block> blocks = new ArrayList<CatchupManifest.Block>();
            JSONArray array = body.getJSONArray("blocks");
            for (int index = 0; index < array.length(); index++) {
                JSONObject item = array.getJSONObject(index);
                blocks.add(new CatchupManifest.Block(parseTime(item.getString("start")),
                        item.getDouble("duration_seconds"), item.getString("url")));
            }
            return new CatchupManifest(parseTime(body.getString("requested_start")),
                    parseTime(body.getString("actual_start")), parseTime(body.getString("latest")),
                    blocks, nullableTime(body, "next_available_start"));
        } catch (JSONException error) {
            throw malformed("服务器返回的回看清单无效", error);
        } catch (IllegalArgumentException error) {
            throw malformed("服务器返回的回看清单无效", error);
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

    private static String catchupPath(String channelId, String endpoint) throws TerminalApiException {
        if (isBlank(channelId) || channelId.indexOf('/') >= 0 || channelId.indexOf('?') >= 0) {
            throw new TerminalApiException("CFG-01", "回看频道标识无效");
        }
        return "/api/v1/terminal/channels/" + channelId + "/catchup/" + endpoint;
    }

    private static List<CatchupRange> parseRanges(JSONArray values)
            throws JSONException, TerminalApiException {
        List<CatchupRange> result = new ArrayList<CatchupRange>();
        for (int index = 0; index < values.length(); index++) {
            JSONObject item = values.getJSONObject(index);
            result.add(new CatchupRange(parseTime(item.getString("start")), parseTime(item.getString("end"))));
        }
        return result;
    }

    private static Long nullableTime(JSONObject body, String key)
            throws JSONException, TerminalApiException {
        return body.isNull(key) ? null : Long.valueOf(parseTime(body.getString(key)));
    }

    private static long parseTime(String value) throws TerminalApiException {
        try {
            return com.example.iptv.legacy.ui.IsoTimeParser.parseMillis(value);
        } catch (ParseException error) {
            throw malformed("服务器返回的时间格式无效", error);
        }
    }

    private static String formatTime(long value) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(value));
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

    private static void requireCatchupSuccessful(Response response, String action)
            throws TerminalApiException {
        if (response.isSuccessful()) return;

        String body = bodyText(response);
        CatchupErrorDetail detail = parseCatchupError(body);
        if (detail != null) {
            String message = catchupMessage(detail.code);
            if (message == null) {
                message = response.code() >= 500 ? "回看服务暂不可用" : "回看服务异常";
            }
            throw new TerminalApiException(detail.code, message, response.code() >= 500,
                    detail.code, detail.message);
        }
        if (response.code() == 401 || response.code() == 403) {
            throw new TerminalApiException("AUTH-01", action + "，终端凭据已失效");
        }
        if (response.code() == 404) {
            throw new TerminalApiException("REG-01", action + "（HTTP 404）");
        }
        if (response.code() >= 500) {
            throw new TerminalApiException("NET-01", "回看服务暂不可用");
        }
        throw new TerminalApiException("REG-01", action + "（HTTP " + response.code() + "）");
    }

    private static CatchupErrorDetail parseCatchupError(String body) {
        if (isBlank(body)) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject detail = root.optJSONObject("detail");
            if (detail == null) return null;
            String code = detail.optString("code", null);
            if (isBlank(code)) return null;
            String message = nullableText(detail, "message");
            return new CatchupErrorDetail(code, message);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static String catchupMessage(String code) {
        if ("CHANNEL_NOT_AVAILABLE".equals(code)) return "频道暂不可回看";
        if ("NO_RECORDING".equals(code)) return "暂无可回看录像";
        if ("RECORDING_GAP".equals(code)) return "该时间段无录像";
        if ("TIME_EXPIRED".equals(code)) return "录像已过期";
        if ("TIME_IN_FUTURE".equals(code)) return "不能选择未来时间";
        if ("INVALID_TIMESTAMP".equals(code)) return "时间格式无效";
        if ("RECORDER_UNAVAILABLE".equals(code)) return "录像服务暂不可用";
        return null;
    }

    private static final class CatchupErrorDetail {
        final String code;
        final String message;
        CatchupErrorDetail(String code, String message) {
            this.code = code;
            this.message = message;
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

    private static TerminalApiException malformed(String message, Throwable cause) {
        return new TerminalApiException("CFG-01", message, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().length() == 0;
    }
}
