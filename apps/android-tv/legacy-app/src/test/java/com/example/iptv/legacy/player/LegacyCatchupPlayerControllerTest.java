package com.example.iptv.legacy.player;

import com.example.iptv.legacy.data.TerminalApiException;
import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;
import com.example.iptv.legacy.model.Channel;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class LegacyCatchupPlayerControllerTest {
    @Test public void startsRecordedMp4PausesResumesSeeksAndReleasesOnePlayer() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = available("one", 0L, 120000L);
        repository.manifest = manifest(0L, 120000L, "/playback/get?one.mp4");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);

        executor.runAll();
        assertEquals("/playback/get?one.mp4", engine.lastUrl);
        assertEquals(1, controller.getOwnedPlayerCount());
        engine.ready(engine.lastGeneration);
        controller.togglePlayPause();
        assertFalse(engine.playing);
        controller.togglePlayPause();
        assertTrue(engine.playing);
        controller.seekBySeconds(30L);
        executor.runAll();
        controller.release();
        assertTrue(engine.released);
        assertEquals(0, controller.getOwnedPlayerCount());
    }

    @Test public void replacementAndTerminalStatesRejectStaleRequestsAndPreserveSameTimeOnChannelChange() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = available("one", 0L, 120000L);
        repository.manifest = manifest(0L, 120000L, "/playback/get?one.mp4");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);

        controller.selectChannel("two");
        repository.ranges = available("two", 0L, 120000L);
        repository.manifest = manifest(0L, 120000L, "/playback/get?two.mp4");
        executor.runLast();
        assertEquals("two", controller.getState().getChannel().getId());
        assertEquals(0L, engine.lastPosition);
        executor.runAll();
        assertEquals("/playback/get?two.mp4", engine.lastUrl);

        controller.seekBySeconds(200L);
        assertEquals(LegacyCatchupPlayerController.Status.LATEST, controller.getState().getStatus());
        assertFalse(engine.playing);
        int prepares = engine.prepareCount;
        executor.runAll();
        assertEquals(prepares, engine.prepareCount);
    }

    @Test public void mapsApiErrorsAndDoesNotUseLiveController() {
        FakeRepository repository = new FakeRepository();
        repository.error = new TerminalApiException("AUTH-01", "终端凭据已失效");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);
        executor.runAll();
        assertEquals(LegacyCatchupPlayerController.Status.ERROR, controller.getState().getStatus());
        assertEquals("终端凭据已失效", controller.getState().getErrorMessage());
        assertFalse(controller.usesLivePlayerController());
    }

    @Test public void channelChangePreservesTheCurrentAbsoluteTimeWhenAvailable() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = available("one", 0L, 120000L);
        repository.manifest = manifest(0L, 120000L, "/playback/get?one.mp4");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);
        executor.runAll();
        engine.lastPosition = 30000L;

        repository.ranges = available("two", 0L, 120000L);
        repository.manifest = manifest(0L, 120000L, "/playback/get?two.mp4");
        controller.selectChannel("two");
        executor.runAll();

        assertEquals("/playback/get?two.mp4", engine.lastUrl);
        assertEquals(30000L, engine.lastPosition);
    }

    @Test public void oldCallbacksAfterSeekChannelAndBlockReplacementAreIgnored() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = available("one", 0L, 120000L);
        repository.manifest = twoBlockManifest("/playback/get?one");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);
        executor.runAll();
        long first = engine.lastGeneration;

        controller.seekBySeconds(30L);
        executor.runAll();
        long seek = engine.lastGeneration;
        engine.ready(first);
        engine.error(first, "old seek error");
        assertEquals(LegacyCatchupPlayerController.Status.LOADING, controller.getState().getStatus());

        repository.ranges = available("two", 0L, 120000L);
        repository.manifest = twoBlockManifest("/playback/get?two");
        controller.selectChannel("two");
        executor.runAll();
        long channel = engine.lastGeneration;
        engine.ready(seek);
        engine.error(seek, "old channel error");
        assertEquals(LegacyCatchupPlayerController.Status.LOADING, controller.getState().getStatus());

        engine.ended(channel);
        long block = engine.lastGeneration;
        assertTrue(block > channel);
        engine.ended(channel);
        engine.error(channel, "old block error");
        assertEquals(LegacyCatchupPlayerController.Status.LOADING, controller.getState().getStatus());
        engine.ready(block);
        assertEquals(LegacyCatchupPlayerController.Status.PLAYING, controller.getState().getStatus());
    }

    @Test public void oldProductionAdapterListenerIsRejectedAfterReplacementWhileNewListenerPlays() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = available("one", 0L, 120000L);
        repository.manifest = manifest(0L, 120000L, "/playback/get?one.mp4");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);
        executor.runAll();

        GenerationBoundPlayerListener.Callback oldListener =
                GenerationBoundPlayerListener.create(engine.lastGeneration, engine.listener);
        controller.seekBySeconds(30L);
        executor.runAll();
        GenerationBoundPlayerListener.Callback newListener =
                GenerationBoundPlayerListener.create(engine.lastGeneration, engine.listener);

        oldListener.onPlaybackStateChanged(com.google.android.exoplayer2.Player.STATE_READY);
        oldListener.onPlaybackStateChanged(com.google.android.exoplayer2.Player.STATE_ENDED);
        oldListener.dispatchError("stale");
        assertEquals(LegacyCatchupPlayerController.Status.LOADING, controller.getState().getStatus());

        newListener.onPlaybackStateChanged(com.google.android.exoplayer2.Player.STATE_READY);
        assertEquals(LegacyCatchupPlayerController.Status.PLAYING, controller.getState().getStatus());
    }

    @Test public void callbacksAfterLatestAndReleaseCannotRevivePlayback() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = available("one", 0L, 60000L);
        repository.manifest = manifest(0L, 60000L, "/playback/get?one.mp4");
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);
        executor.runAll();
        long media = engine.lastGeneration;

        controller.seekBySeconds(90L);
        assertEquals(LegacyCatchupPlayerController.Status.LATEST, controller.getState().getStatus());
        engine.ready(media);
        engine.ended(media);
        engine.error(media, "old latest error");
        assertEquals(LegacyCatchupPlayerController.Status.LATEST, controller.getState().getStatus());

        controller.release();
        engine.ready(media);
        engine.ended(media);
        engine.error(media, "old release error");
        assertTrue(engine.released);
    }

    @Test public void callbacksAfterGapCannotRevivePlayback() {
        FakeRepository repository = new FakeRepository();
        repository.ranges = gapped("one");
        repository.manifest = gapManifest();
        FakeEngine engine = new FakeEngine();
        FakeExecutor executor = new FakeExecutor();
        LegacyCatchupPlayerController controller = controller(repository, engine, executor);
        executor.runAll();
        long media = engine.lastGeneration;

        controller.seekBySeconds(90L);
        assertEquals(LegacyCatchupPlayerController.Status.GAP, controller.getState().getStatus());
        engine.ready(media);
        engine.ended(media);
        engine.error(media, "old gap error");
        assertEquals(LegacyCatchupPlayerController.Status.GAP, controller.getState().getStatus());
    }

    private static LegacyCatchupPlayerController controller(FakeRepository repository,
                                                             FakeEngine engine,
                                                             FakeExecutor executor) {
        return new LegacyCatchupPlayerController(
                Arrays.asList(channel("one", 1), channel("two", 2)), "one",
                repository, engine, executor);
    }

    private static Channel channel(String id, int number) {
        return new Channel(id, number, id, id, number, null, null, null);
    }

    private static CatchupRange.Availability available(String channel, long start, long end) {
        CatchupRange range = new CatchupRange(start, end);
        return new CatchupRange.Availability(channel, start, end, start, end,
                Collections.singletonList(range), Collections.<CatchupRange>emptyList(), true);
    }

    private static CatchupManifest manifest(long start, long latest, String url) {
        return new CatchupManifest(start, start, latest,
                Collections.singletonList(new CatchupManifest.Block(start, (latest - start) / 1000D, url)), null);
    }

    private static CatchupManifest twoBlockManifest(String url) {
        return new CatchupManifest(0L, 0L, 120000L, Arrays.asList(
                new CatchupManifest.Block(0L, 60D, url + "-one.mp4"),
                new CatchupManifest.Block(60000L, 60D, url + "-two.mp4")), null);
    }

    private static CatchupRange.Availability gapped(String channel) {
        CatchupRange first = new CatchupRange(0L, 60000L);
        CatchupRange second = new CatchupRange(120000L, 180000L);
        return new CatchupRange.Availability(channel, 0L, 180000L, 0L, 180000L,
                Arrays.asList(first, second), Collections.singletonList(new CatchupRange(60000L, 120000L)), true);
    }

    private static CatchupManifest gapManifest() {
        return new CatchupManifest(0L, 0L, 180000L,
                Collections.singletonList(new CatchupManifest.Block(0L, 60D, "/playback/get?gap.mp4")),
                Long.valueOf(120000L));
    }

    private static final class FakeRepository implements LegacyCatchupPlayerController.Repository {
        CatchupRange.Availability ranges;
        CatchupManifest manifest;
        TerminalApiException error;
        @Override public CatchupRange.Availability fetchRanges(String channelId) throws TerminalApiException {
            if (error != null) throw error;
            return ranges;
        }
        @Override public CatchupManifest fetchManifest(String channelId, long start) throws TerminalApiException {
            if (error != null) throw error;
            return manifest;
        }
    }

    private static final class FakeExecutor implements LegacyCatchupPlayerController.RequestExecutor {
        final Deque<Runnable> values = new ArrayDeque<Runnable>();
        @Override public void execute(Runnable value) { values.addLast(value); }
        void runAll() { while (!values.isEmpty()) values.removeFirst().run(); }
        void runLast() { values.removeLast().run(); }
    }

    private static final class FakeEngine implements LegacyCatchupPlayerController.Engine {
        Listener listener;
        String lastUrl;
        long lastPosition;
        long lastGeneration;
        int prepareCount;
        boolean playing;
        boolean released;
        @Override public void setListener(Listener value) { if (value != null) listener = value; }
        @Override public void prepare(String url, long positionMs, long generation) { lastUrl = url; lastPosition = positionMs; lastGeneration = generation; prepareCount++; playing = true; }
        @Override public long position() { return lastPosition; }
        @Override public boolean isPlaying() { return playing; }
        @Override public void play() { playing = true; }
        @Override public void pause() { playing = false; }
        @Override public void retry() { playing = true; }
        @Override public void release() { released = true; }
        void ready(long generation) { listener.onReady(generation); }
        void ended(long generation) { listener.onEnded(generation); }
        void error(long generation, String message) { listener.onError(generation, message); }
    }
}
