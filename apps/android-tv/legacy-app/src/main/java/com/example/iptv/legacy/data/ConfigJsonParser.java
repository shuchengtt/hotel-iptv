package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.Announcement;
import com.example.iptv.legacy.model.Channel;
import com.example.iptv.legacy.model.HotelContent;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.VodEpisode;
import com.example.iptv.legacy.model.VodTitle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class ConfigJsonParser {
    public PublishedConfig parse(String json) throws ConfigValidationException {
        try {
            JSONObject root = new JSONObject(json);
            long version = root.optLong("version", 0L);
            String etag = text(root, "etag");
            String serverTime = text(root, "server_time");
            validateHeader(version, etag, serverTime);

            HotelContent hotel = parseHotel(root.optJSONObject("hotel"));
            List<Channel> channels = parseChannels(root.optJSONArray("channels"));
            List<Announcement> announcements = parseAnnouncements(
                    root.optJSONArray("announcements"));
            List<VodTitle> vod = parseVod(root.optJSONArray("vod"));
            return new PublishedConfig(version, etag, serverTime, hotel, channels, announcements,
                    vod);
        } catch (ConfigValidationException error) {
            throw error;
        } catch (JSONException error) {
            throw new ConfigValidationException("发布配置 JSON 无效", error);
        } catch (RuntimeException error) {
            throw new ConfigValidationException("发布配置 JSON 无效", error);
        }
    }

    private static void validateHeader(long version, String etag, String serverTime)
            throws ConfigValidationException {
        if (version <= 0L) {
            throw new ConfigValidationException("配置版本无效");
        }
        if (isBlank(etag)) {
            throw new ConfigValidationException("配置 ETag 为空");
        }
        if (!etag.equals("W/\"iptv-config-" + version + "\"")) {
            throw new ConfigValidationException("配置 ETag 与版本不一致");
        }
        if (isBlank(serverTime)) {
            throw new ConfigValidationException("服务器时间为空");
        }
    }

    private static HotelContent parseHotel(JSONObject value)
            throws JSONException, ConfigValidationException {
        if (value == null) {
            return null;
        }
        String logoUrl = nullableText(value, "logo_url");
        validateHttpUrl(logoUrl, "酒店图片地址无效");
        JSONArray gallery = value.optJSONArray("gallery_urls");
        List<String> galleryUrls = new ArrayList<String>();
        if (gallery != null) {
            for (int index = 0; index < gallery.length(); index++) {
                String url = gallery.getString(index);
                validateHttpUrl(url, "酒店图片地址无效");
                galleryUrls.add(url);
            }
        }
        return new HotelContent(
                text(value, "name"),
                text(value, "welcome_message"),
                text(value, "description"),
                text(value, "phone"),
                text(value, "address"),
                logoUrl,
                galleryUrls
        );
    }

    private static List<Channel> parseChannels(JSONArray values)
            throws JSONException, ConfigValidationException {
        List<Channel> channels = new ArrayList<Channel>();
        Set<String> ids = new HashSet<String>();
        Set<Integer> numbers = new HashSet<Integer>();
        if (values == null) {
            return channels;
        }
        for (int index = 0; index < values.length(); index++) {
            JSONObject value = values.getJSONObject(index);
            String id = text(value, "id");
            int number = value.optInt("number", 0);
            String name = text(value, "name");
            if (isBlank(id) || isBlank(name)) {
                throw new ConfigValidationException("频道信息不完整");
            }
            if (number <= 0) {
                throw new ConfigValidationException("频道号必须大于 0");
            }
            if (!ids.add(id)) {
                throw new ConfigValidationException("频道 ID 重复");
            }
            if (!numbers.add(number)) {
                throw new ConfigValidationException("频道号重复");
            }

            String rtspUrl = nullableText(value, "rtsp_url");
            String hlsUrl = nullableText(value, "hls_url");
            boolean rtspValid = hasScheme(rtspUrl, "rtsp");
            boolean hlsValid = hasScheme(hlsUrl, "http", "https");
            if (!rtspValid && !hlsValid) {
                throw new ConfigValidationException("频道 " + number + " 的播放地址无效");
            }
            String preferredProtocol = value.optString("preferred_protocol", "hls");
            if (!"hls".equals(preferredProtocol) && !"rtsp".equals(preferredProtocol)) {
                throw new ConfigValidationException(
                        "频道 " + number + " 的首选播放协议无效");
            }
            String logoUrl = nullableText(value, "logo_url");
            validateHttpUrl(logoUrl, "频道 " + number + " 的台标地址无效");
            channels.add(new Channel(
                    id,
                    number,
                    name,
                    text(value, "slug"),
                    value.optInt("sort_order", 0),
                    logoUrl,
                    rtspValid ? rtspUrl : null,
                    hlsValid ? hlsUrl : null,
                    preferredProtocol
            ));
        }
        return channels;
    }

    private static List<Announcement> parseAnnouncements(JSONArray values)
            throws JSONException {
        List<Announcement> announcements = new ArrayList<Announcement>();
        if (values == null) {
            return announcements;
        }
        for (int index = 0; index < values.length(); index++) {
            JSONObject value = values.getJSONObject(index);
            announcements.add(new Announcement(
                    text(value, "id"),
                    text(value, "title"),
                    text(value, "summary"),
                    text(value, "content"),
                    text(value, "starts_at"),
                    text(value, "ends_at"),
                    value.optInt("sort_order", 0)
            ));
        }
        return announcements;
    }

    private static List<VodTitle> parseVod(JSONArray values)
            throws JSONException, ConfigValidationException {
        List<VodTitle> titles = new ArrayList<VodTitle>();
        Set<String> titleIds = new HashSet<String>();
        Set<String> episodeIds = new HashSet<String>();
        Set<String> categories = new HashSet<String>();
        categories.add("movie");
        categories.add("tv_series");
        categories.add("variety");
        categories.add("animation");
        categories.add("short_drama");
        if (values == null) {
            return titles;
        }
        for (int index = 0; index < values.length(); index++) {
            JSONObject value = values.getJSONObject(index);
            String id = text(value, "id");
            String title = text(value, "title");
            String category = text(value, "category");
            if (isBlank(id) || isBlank(title)) {
                throw new ConfigValidationException("点播节目信息不完整");
            }
            if (!titleIds.add(id)) {
                throw new ConfigValidationException("点播节目 ID 重复");
            }
            if (!categories.contains(category)) {
                throw new ConfigValidationException("点播节目分类无效");
            }
            String coverUrl = nullableText(value, "cover_url");
            validateHttpUrl(coverUrl, "点播封面地址无效");
            JSONArray episodeValues = value.optJSONArray("episodes");
            if (episodeValues == null || episodeValues.length() == 0) {
                throw new ConfigValidationException("点播节目必须包含分集");
            }
            List<VodEpisode> episodes = new ArrayList<VodEpisode>();
            for (int episodeIndex = 0; episodeIndex < episodeValues.length(); episodeIndex++) {
                JSONObject episode = episodeValues.getJSONObject(episodeIndex);
                String episodeId = text(episode, "id");
                String name = text(episode, "name");
                int number = episode.optInt("episode_number", 0);
                long duration = episode.optLong("duration_ms", 0L);
                int width = episode.optInt("width", 0);
                int height = episode.optInt("height", 0);
                if (isBlank(episodeId) || isBlank(name)) {
                    throw new ConfigValidationException("点播分集信息不完整");
                }
                if (!episodeIds.add(episodeId)) {
                    throw new ConfigValidationException("点播分集 ID 重复");
                }
                if (number <= 0) {
                    throw new ConfigValidationException("点播集数必须大于 0");
                }
                if (duration <= 0L || width <= 0 || height <= 0) {
                    throw new ConfigValidationException("点播媒体信息无效");
                }
                String mediaUrl = text(episode, "media_url");
                if (!hasHttpHost(mediaUrl)) {
                    throw new ConfigValidationException("点播媒体地址无效");
                }
                String videoCodec = text(episode, "video_codec");
                String audioCodec = text(episode, "audio_codec");
                if (!"h264".equals(videoCodec) || !"aac".equals(audioCodec)) {
                    throw new ConfigValidationException("点播媒体编码不兼容");
                }
                episodes.add(new VodEpisode(
                        episodeId, number, name, mediaUrl, duration, width, height,
                        videoCodec, audioCodec, episode.optInt("sort_order", 0)));
            }
            titles.add(new VodTitle(
                    id, title, category, coverUrl, text(value, "introduction"),
                    value.optInt("sort_order", 0), episodes));
        }
        return titles;
    }

    private static boolean hasHttpHost(String value) {
        if (!hasScheme(value, "http", "https")) {
            return false;
        }
        try {
            return !isBlank(new URI(value).getHost());
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void validateHttpUrl(String value, String message)
            throws ConfigValidationException {
        if (value != null && !hasScheme(value, "http", "https")) {
            throw new ConfigValidationException(message);
        }
    }

    private static boolean hasScheme(String value, String... schemes) {
        if (isBlank(value)) {
            return false;
        }
        try {
            String scheme = new URI(value).getScheme();
            if (scheme == null) {
                return false;
            }
            String normalized = scheme.toLowerCase(Locale.US);
            for (String allowed : schemes) {
                if (allowed.equals(normalized)) {
                    return true;
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String text(JSONObject value, String key) {
        String result = value.optString(key, "");
        return result == null ? "" : result;
    }

    private static String nullableText(JSONObject value, String key) {
        if (value.isNull(key)) {
            return null;
        }
        String result = value.optString(key, null);
        return isBlank(result) ? null : result;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().length() == 0;
    }
}
