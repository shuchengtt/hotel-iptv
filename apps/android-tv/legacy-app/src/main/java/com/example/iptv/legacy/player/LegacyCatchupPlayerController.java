package com.example.iptv.legacy.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.example.iptv.legacy.data.TerminalApiException;
import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;
import com.example.iptv.legacy.model.Channel;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** A single recorded-media owner; every async response is gated by a request version. */
public final class LegacyCatchupPlayerController {
    public interface Repository {
        CatchupRange.Availability fetchRanges(String channelId) throws TerminalApiException;
        CatchupManifest fetchManifest(String channelId, long startEpochMs) throws TerminalApiException;
    }
    public interface RequestExecutor { void execute(Runnable value); }
    private interface Dispatcher { void dispatch(Runnable value); }
    public interface Engine {
        interface Listener { void onReady(long generation); void onEnded(long generation); void onError(long generation, String message); }
        void setListener(Listener value); void prepare(String url, long positionMs, long generation); long position();
        boolean isPlaying(); void play(); void pause(); void retry(); void release();
    }
    public interface Listener { void onStateChanged(State state); }
    public enum Status { LOADING, PLAYING, PAUSED, GAP, LATEST, EMPTY, ERROR }

    public static final class State {
        private final Channel channel;
        private final CatchupRange.Availability availability;
        private final CatchupManifest manifest;
        private final Long playbackTime;
        private final Long nextAvailableStart;
        private final Status status;
        private final String errorMessage;
        State(Channel channel, CatchupRange.Availability availability, CatchupManifest manifest,
              Long playbackTime, Long nextAvailableStart, Status status, String errorMessage) {
            this.channel = channel; this.availability = availability; this.manifest = manifest;
            this.playbackTime = playbackTime; this.nextAvailableStart = nextAvailableStart;
            this.status = status; this.errorMessage = errorMessage;
        }
        public Channel getChannel() { return channel; }
        public CatchupRange.Availability getAvailability() { return availability; }
        public CatchupManifest getManifest() { return manifest; }
        public Long getPlaybackTime() { return playbackTime; }
        public Long getNextAvailableStart() { return nextAvailableStart; }
        public Status getStatus() { return status; }
        public String getErrorMessage() { return errorMessage; }
    }

    private final List<Channel> channels;
    private final Repository repository;
    private final Engine engine;
    private final RequestExecutor executor;
    private final Dispatcher dispatcher;
    private Listener listener;
    private int channelIndex;
    private int blockIndex = -1;
    private long requestVersion;
    private long mediaGeneration;
    private boolean released;
    private State state;

    public LegacyCatchupPlayerController(Context context, List<Channel> channels, String initialChannelId,
                                         Repository repository) {
        this(channels, initialChannelId, repository, new ExoEngine(context), new ThreadExecutor(),
                new HandlerDispatcher());
    }

    public LegacyCatchupPlayerController(List<Channel> channels, String initialChannelId,
                                         Repository repository, Engine engine, RequestExecutor executor) {
        this(channels, initialChannelId, repository, engine, executor, new DirectDispatcher());
    }

    private LegacyCatchupPlayerController(List<Channel> channels, String initialChannelId,
                                          Repository repository, Engine engine, RequestExecutor executor,
                                          Dispatcher dispatcher) {
        if (channels == null || channels.isEmpty()) throw new IllegalArgumentException("channels");
        this.channels = new ArrayList<Channel>(channels);
        Collections.sort(this.channels, new Comparator<Channel>() {
            @Override public int compare(Channel left, Channel right) {
                if (left.getSortOrder() != right.getSortOrder()) return left.getSortOrder() < right.getSortOrder() ? -1 : 1;
                return left.getNumber() < right.getNumber() ? -1 : left.getNumber() == right.getNumber() ? 0 : 1;
            }
        });
        this.repository = repository; this.engine = engine; this.executor = executor; this.dispatcher = dispatcher;
        channelIndex = findChannel(initialChannelId);
        if (channelIndex < 0) channelIndex = 0;
        state = new State(currentChannel(), null, null, null, null, Status.LOADING, null);
        engine.setListener(new Engine.Listener() {
            @Override public void onReady(long generation) {
                if (currentMedia(generation) && state.status == Status.LOADING) {
                    publish(copy(state, Status.PLAYING, null, playbackTime(), null));
                }
            }
            @Override public void onEnded(long generation) {
                if (currentMedia(generation)) advanceBlock();
            }
            @Override public void onError(long generation, String message) {
                if (currentMedia(generation)) publish(copy(state, Status.ERROR,
                        blank(message) ? "回看播放失败" : message, state.playbackTime, null));
            }
        });
        loadChannel(null);
    }

    public void setListener(Listener value) { listener = value; if (value != null) value.onStateChanged(state); }
    public State getState() { return state; }
    public int getOwnedPlayerCount() { return released ? 0 : 1; }
    public boolean usesLivePlayerController() { return false; }
    public ExoPlayer getPlayer() { return engine instanceof ExoEngine ? ((ExoEngine) engine).player : null; }

    public void togglePlayPause() {
        if (released) return;
        if (state.status == Status.PLAYING) { engine.pause(); publish(copy(state, Status.PAUSED, null, playbackTime(), null)); }
        else if (state.status == Status.PAUSED) { engine.play(); publish(copy(state, Status.PLAYING, null, playbackTime(), null)); }
    }

    public void seekBySeconds(long seconds) {
        if (released || state.availability == null) return;
        Long current = playbackTime();
        if (current == null) return;
        LegacyCatchupTimeline.SeekResult result = LegacyCatchupTimeline.seek(current.longValue(), seconds, state.availability.getRanges());
        if (result.getKind() == LegacyCatchupTimeline.SeekResult.Kind.POSITION) loadManifest(result.getTime());
        else if (result.getKind() == LegacyCatchupTimeline.SeekResult.Kind.GAP) enterGap(current, result.getNextAvailableStart());
        else enterLatest(result.getTime());
    }

    public void selectTime(long value) {
        if (!released && state.availability != null && contains(state.availability.getRanges(), value)) loadManifest(value);
    }

    public void selectChannel(String channelId) {
        int next = findChannel(channelId);
        if (released || next < 0 || next == channelIndex) return;
        Long prior = playbackTime();
        channelIndex = next;
        publish(new State(currentChannel(), null, null, prior, null, Status.LOADING, null));
        loadChannel(prior);
    }

    public void channelUp() { selectChannel(channels.get((channelIndex + 1) % channels.size()).getId()); }
    public void channelDown() { selectChannel(channels.get((channelIndex - 1 + channels.size()) % channels.size()).getId()); }
    public void retry() { if (!released) loadChannel(playbackTime()); }

    public void release() {
        if (released) return;
        released = true;
        requestVersion++;
        invalidateMedia();
        engine.setListener(null);
        engine.release();
    }

    private void loadChannel(final Long preferred) {
        final long version = nextVersion();
        invalidateMedia();
        engine.pause();
        publish(new State(currentChannel(), null, null, preferred, null, Status.LOADING, null));
        final String channelId = currentChannel().getId();
        executor.execute(new Runnable() {
            @Override public void run() {
                try {
                    final CatchupRange.Availability availability = repository.fetchRanges(channelId);
                    dispatcher.dispatch(new Runnable() {
                        @Override public void run() {
                            if (!current(version)) return;
                            if (!availability.isAvailable()) { publish(new State(currentChannel(), availability, null, null, null, Status.EMPTY, null)); return; }
                            Long target = preferred == null ? null : LegacyCatchupTimeline.preserveChannelTime(preferred.longValue(), availability.getRanges());
                            if (target == null) target = Long.valueOf(availability.getRanges().get(0).getStart());
                            loadManifest(version, availability, target.longValue());
                        }
                    });
                } catch (final Exception error) { dispatcher.dispatch(new Runnable() {
                    @Override public void run() { if (current(version)) publishError(error); }
                }); }
            }
        });
    }

    private void loadManifest(long target) {
        if (state.availability == null) return;
        loadManifest(nextVersion(), state.availability, target);
    }

    private void loadManifest(final long version, final CatchupRange.Availability availability, final long target) {
        invalidateMedia();
        engine.pause();
        publish(new State(currentChannel(), availability, null, Long.valueOf(target), null, Status.LOADING, null));
        final String channelId = currentChannel().getId();
        executor.execute(new Runnable() {
            @Override public void run() {
                try {
                    final CatchupManifest manifest = repository.fetchManifest(channelId, target);
                    dispatcher.dispatch(new Runnable() {
                        @Override public void run() { if (current(version)) activate(availability, manifest, target); }
                    });
                } catch (final Exception error) { dispatcher.dispatch(new Runnable() {
                    @Override public void run() { if (current(version)) publishError(error); }
                }); }
            }
        });
    }

    private void activate(CatchupRange.Availability availability, CatchupManifest manifest, long target) {
        int next = blockContaining(manifest, target);
        if (next < 0) { if (target >= manifest.getLatest()) enterLatest(manifest.getLatest()); else enterGap(Long.valueOf(target), manifest.getNextAvailableStart()); return; }
        blockIndex = next;
        CatchupManifest.Block block = manifest.getBlocks().get(blockIndex);
        publish(new State(currentChannel(), availability, manifest, Long.valueOf(target), null, Status.LOADING, null));
        prepareMedia(block, Math.max(0L, target - block.getStart()));
    }

    private void advanceBlock() {
        if (released || state.manifest == null || blockIndex < 0) return;
        LegacyCatchupTimeline.BlockTransition result = LegacyCatchupTimeline.onBlockEnded(blockIndex,
                state.manifest.getBlocks(), state.manifest.getLatest(), state.manifest.getNextAvailableStart());
        if (result.getKind() == LegacyCatchupTimeline.BlockTransition.Kind.NEXT) {
            blockIndex++;
            CatchupManifest.Block block = result.getBlock();
            publish(copy(state, Status.LOADING, null, Long.valueOf(block.getStart()), null));
            prepareMedia(block, 0L);
        } else if (result.getKind() == LegacyCatchupTimeline.BlockTransition.Kind.GAP) {
            enterGap(Long.valueOf(state.manifest.getBlocks().get(blockIndex).getEnd()), result.getNextAvailableStart());
        } else enterLatest(result.getTime());
    }

    private void enterGap(Long time, Long next) { requestVersion++; invalidateMedia(); engine.pause(); publish(copy(state, Status.GAP, null, time, next)); }
    private void enterLatest(long time) { requestVersion++; invalidateMedia(); engine.pause(); publish(copy(state, Status.LATEST, null, Long.valueOf(time), null)); }
    private long nextVersion() { return ++requestVersion; }
    private boolean current(long version) { return !released && version == requestVersion; }
    private boolean currentMedia(long generation) { return !released && generation == mediaGeneration; }
    private void invalidateMedia() { mediaGeneration++; }
    private void prepareMedia(CatchupManifest.Block block, long positionMs) {
        long generation = ++mediaGeneration;
        engine.prepare(block.getUrl(), positionMs, generation);
    }
    private Long playbackTime() {
        if (state.manifest == null || blockIndex < 0) return state.playbackTime;
        return Long.valueOf(state.manifest.getBlocks().get(blockIndex).getStart() + Math.max(0L, engine.position()));
    }
    private void publishError(Exception error) { publish(copy(state, Status.ERROR, error.getMessage() == null ? "回看服务异常" : error.getMessage(), state.playbackTime, null)); }
    private void publish(State value) { state = value; if (listener != null) listener.onStateChanged(value); }
    private State copy(State source, Status status, String error, Long time, Long next) { return new State(source.channel, source.availability, source.manifest, time, next, status, error); }
    private Channel currentChannel() { return channels.get(channelIndex); }
    private int findChannel(String id) { for (int index = 0; index < channels.size(); index++) if (channels.get(index).getId().equals(id)) return index; return -1; }
    private static int blockContaining(CatchupManifest value, long time) { for (int index = 0; index < value.getBlocks().size(); index++) { CatchupManifest.Block block = value.getBlocks().get(index); if (time >= block.getStart() && time < block.getEnd()) return index; } return -1; }
    private static boolean contains(List<CatchupRange> values, long time) { for (CatchupRange value : values) if (value.contains(time)) return true; return false; }
    private static boolean blank(String value) { return value == null || value.trim().length() == 0; }

    private static final class ThreadExecutor implements RequestExecutor {
        @Override public void execute(final Runnable value) { new Thread(value, "legacy-catchup").start(); }
    }

    private static final class DirectDispatcher implements Dispatcher {
        @Override public void dispatch(Runnable value) { value.run(); }
    }

    private static final class HandlerDispatcher implements Dispatcher {
        private final Handler handler = new Handler(Looper.getMainLooper());
        @Override public void dispatch(Runnable value) { handler.post(value); }
    }

    private static final class ExoEngine implements Engine {
        final ExoPlayer player;
        private Listener listener;
        private Player.Listener mediaListener;
        private boolean released;
        ExoEngine(Context context) {
            player = new ExoPlayer.Builder(context).setLoadControl(new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(5000, 30000, 1000, 2000).build()).build();
        }
        @Override public void setListener(Listener value) {
            listener = value;
            if (value == null) detachMediaListener();
        }
        @Override public void prepare(String url, long positionMs, long generation) {
            if (released || listener == null) return;
            detachMediaListener();
            player.stop();
            player.clearMediaItems();
            mediaListener = GenerationBoundPlayerListener.create(generation, listener);
            player.addListener(mediaListener);
            ProgressiveMediaSource source = new ProgressiveMediaSource.Factory(new DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)).createMediaSource(MediaItem.fromUri(url));
            player.setMediaSource(source, positionMs); player.prepare(); player.setPlayWhenReady(true);
        }
        @Override public long position() { return Math.max(0L, player.getCurrentPosition()); }
        @Override public boolean isPlaying() { return player.isPlaying(); }
        @Override public void play() { player.play(); }
        @Override public void pause() { player.pause(); }
        @Override public void retry() { player.prepare(); player.play(); }
        @Override public void release() {
            if (released) return;
            released = true;
            detachMediaListener();
            listener = null;
            player.stop();
            player.clearMediaItems();
            player.release();
        }
        private void detachMediaListener() {
            if (mediaListener == null) return;
            player.removeListener(mediaListener);
            mediaListener = null;
        }
    }
}
