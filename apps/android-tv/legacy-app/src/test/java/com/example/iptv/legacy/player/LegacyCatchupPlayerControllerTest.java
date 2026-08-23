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
        engine.ready();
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
        int prepareCount;
        boolean playing;
        boolean released;
        @Override public void setListener(Listener value) { listener = value; }
        @Override public void prepare(String url, long positionMs) { lastUrl = url; lastPosition = positionMs; prepareCount++; playing = true; }
        @Override public long position() { return lastPosition; }
        @Override public boolean isPlaying() { return playing; }
        @Override public void play() { playing = true; }
        @Override public void pause() { playing = false; }
        @Override public void retry() { playing = true; }
        @Override public void release() { released = true; }
        void ready() { listener.onReady(); }
    }
}
