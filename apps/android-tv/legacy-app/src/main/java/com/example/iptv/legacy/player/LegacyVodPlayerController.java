package com.example.iptv.legacy.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.example.iptv.legacy.data.LegacyVodResumeStore;
import com.example.iptv.legacy.model.VodEpisode;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class LegacyVodPlayerController {
    public interface Engine {
        interface Listener {
            void onEnded();
            void onError(String message);
        }
        void setListener(Listener listener);
        void prepare(String url, long startPositionMs);
        long position();
        long duration();
        boolean isPlaying();
        void play();
        void pause();
        void seekTo(long positionMs);
        void retry();
        void release();
    }

    public interface PositionStore {
        Long positionFor(String id);
        void save(String id, long position);
        void commit(String id, long position);
        void remove(String id);
    }

    public interface Scheduler {
        void schedule(Runnable value, long delayMs);
        void cancel();
    }

    private final List<VodEpisode> episodes;
    private final Engine engine;
    private final PositionStore positions;
    private final Scheduler scheduler;
    private int index;
    private String error;
    private boolean completed;
    private boolean released;
    private final Runnable periodicSave = new Runnable() {
        @Override public void run() {
            if (released) return;
            if (engine.isPlaying()) positions.save(current().getId(), engine.position());
            scheduler.schedule(this, 10000L);
        }
    };

    public LegacyVodPlayerController(Context context, List<VodEpisode> episodes,
                                     String initialEpisodeId, final LegacyVodResumeStore store) {
        this(episodes, initialEpisodeId, new ExoEngine(context), new PositionStore() {
            @Override public Long positionFor(String id) { return store.positionFor(id); }
            @Override public void save(String id, long position) { store.savePosition(id, position); }
            @Override public void commit(String id, long position) { store.commitPosition(id, position); }
            @Override public void remove(String id) { store.remove(id); }
        }, new HandlerScheduler(new Handler(Looper.getMainLooper())));
    }

    public LegacyVodPlayerController(List<VodEpisode> episodes, String initialEpisodeId,
                                     Engine engine, PositionStore positions, Scheduler scheduler) {
        if (episodes == null || episodes.isEmpty()) throw new IllegalArgumentException("episodes");
        this.episodes = new ArrayList<VodEpisode>(episodes);
        Collections.sort(this.episodes, new Comparator<VodEpisode>() {
            @Override public int compare(VodEpisode left, VodEpisode right) {
                if (left.getSortOrder() != right.getSortOrder()) {
                    return left.getSortOrder() < right.getSortOrder() ? -1 : 1;
                }
                return left.getEpisodeNumber() < right.getEpisodeNumber() ? -1
                        : left.getEpisodeNumber() == right.getEpisodeNumber() ? 0 : 1;
            }
        });
        this.engine = engine;
        this.positions = positions;
        this.scheduler = scheduler;
        this.index = findIndex(initialEpisodeId);
        if (this.index < 0) this.index = 0;
        engine.setListener(new Engine.Listener() {
            @Override public void onEnded() {
                LegacyVodPlayerController.this.positions.remove(current().getId());
                if (!selectIndex(index + 1, false)) {
                    completed = true;
                    LegacyVodPlayerController.this.engine.pause();
                }
            }

            @Override public void onError(String message) { error = message; }
        });
        prepareCurrent();
        scheduler.schedule(periodicSave, 10000L);
    }

    public ExoPlayer getPlayer() {
        return engine instanceof ExoEngine ? ((ExoEngine) engine).player : null;
    }

    public VodEpisode getCurrentEpisode() { return current(); }
    public String getError() { return error; }
    public boolean isCompleted() { return completed; }
    public boolean isPlaying() { return engine.isPlaying(); }
    public long getPosition() { return engine.position(); }
    public long getDuration() { return engine.duration() > 0L ? engine.duration() : current().getDurationMs(); }

    public void togglePlayPause() {
        if (engine.isPlaying()) engine.pause(); else engine.play();
    }

    public void seekBy(long deltaMs) { seekTo(engine.position() + deltaMs); }

    public void seekTo(long positionMs) {
        engine.seekTo(Math.max(0L, Math.min(positionMs, getDuration())));
    }

    public boolean previousEpisode() { return selectIndex(index - 1, true); }
    public boolean nextEpisode() { return selectIndex(index + 1, true); }
    public boolean selectEpisode(String id) { return selectIndex(findIndex(id), true); }

    public void retry() {
        error = null;
        completed = false;
        engine.retry();
    }

    public void release() {
        if (released) return;
        released = true;
        scheduler.cancel();
        positions.commit(current().getId(), engine.position());
        engine.release();
    }

    private boolean selectIndex(int next, boolean persistCurrent) {
        if (next < 0 || next >= episodes.size() || next == index) return false;
        if (persistCurrent) positions.commit(current().getId(), engine.position());
        index = next;
        error = null;
        completed = false;
        prepareCurrent();
        return true;
    }

    private void prepareCurrent() {
        VodEpisode episode = current();
        Long value = positions.positionFor(episode.getId());
        long start = LegacyVodResumeStore.startPosition(
                value == null ? 0L : value.longValue(), episode.getDurationMs());
        engine.prepare(episode.getMediaUrl(), start);
    }

    private int findIndex(String id) {
        for (int value = 0; value < episodes.size(); value++) {
            if (episodes.get(value).getId().equals(id)) return value;
        }
        return -1;
    }

    private VodEpisode current() { return episodes.get(index); }

    private static final class HandlerScheduler implements Scheduler {
        private final Handler handler;
        HandlerScheduler(Handler handler) { this.handler = handler; }
        @Override public void schedule(Runnable value, long delayMs) { handler.postDelayed(value, delayMs); }
        @Override public void cancel() { handler.removeCallbacksAndMessages(null); }
    }

    private static final class ExoEngine implements Engine {
        final ExoPlayer player;
        private Listener listener;
        ExoEngine(Context context) {
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(5000, 30000, 1000, 2000)
                    .build();
            player = new ExoPlayer.Builder(context).setLoadControl(loadControl).build();
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED && listener != null) listener.onEnded();
                }
                @Override public void onPlayerError(PlaybackException playbackError) {
                    if (listener != null) {
                        listener.onError(playbackError.getMessage() == null
                                ? "视频播放失败" : playbackError.getMessage());
                    }
                }
            });
        }
        @Override public void setListener(Listener listener) { this.listener = listener; }
        @Override public void prepare(String url, long startPositionMs) {
            ProgressiveMediaSource source = new ProgressiveMediaSource.Factory(
                    new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true))
                    .createMediaSource(MediaItem.fromUri(url));
            player.setMediaSource(source, startPositionMs);
            player.prepare();
            player.setPlayWhenReady(true);
        }
        @Override public long position() { return Math.max(0L, player.getCurrentPosition()); }
        @Override public long duration() { return Math.max(0L, player.getDuration()); }
        @Override public boolean isPlaying() { return player.isPlaying(); }
        @Override public void play() { player.play(); }
        @Override public void pause() { player.pause(); }
        @Override public void seekTo(long positionMs) { player.seekTo(positionMs); }
        @Override public void retry() { player.prepare(); player.play(); }
        @Override public void release() { player.release(); }
    }
}
