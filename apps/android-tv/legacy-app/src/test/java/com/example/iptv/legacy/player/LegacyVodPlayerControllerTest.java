package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.VodEpisode;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LegacyVodPlayerControllerTest {
    @Test
    public void resumesSeeksTransitionsRetriesAndReleases() {
        FakeEngine engine = new FakeEngine();
        FakePositions positions = new FakePositions();
        positions.values.put("one", 120000L);
        FakeScheduler scheduler = new FakeScheduler();
        LegacyVodPlayerController controller = new LegacyVodPlayerController(
                episodes(), "one", engine, positions, scheduler);

        assertEquals(120000L, engine.preparedPosition);
        engine.position = 5000L;
        engine.duration = 300000L;
        controller.seekBy(-10000L);
        assertEquals(0L, engine.position);
        controller.seekBy(10000L);
        assertEquals(10000L, engine.position);
        controller.togglePlayPause();
        assertFalse(engine.playing);

        engine.position = 80000L;
        assertTrue(controller.nextEpisode());
        assertEquals(Long.valueOf(80000L), positions.values.get("one"));
        assertEquals("two", controller.getCurrentEpisode().getId());
        assertTrue(controller.previousEpisode());
        engine.listener.onEnded();
        assertEquals("two", controller.getCurrentEpisode().getId());
        engine.listener.onEnded();
        assertTrue(controller.isCompleted());

        engine.listener.onError("网络错误");
        assertEquals("网络错误", controller.getError());
        controller.retry();
        assertEquals(1, engine.retryCount);
        engine.position = 90000L;
        controller.release();
        assertEquals(Long.valueOf(90000L), positions.values.get("two"));
        assertTrue(engine.released);
        assertTrue(scheduler.cancelled);
    }

    @Test
    public void periodicallySavesWhilePlaying() {
        FakeEngine engine = new FakeEngine();
        FakePositions positions = new FakePositions();
        FakeScheduler scheduler = new FakeScheduler();
        LegacyVodPlayerController controller = new LegacyVodPlayerController(
                episodes(), "one", engine, positions, scheduler);
        engine.position = 55000L;
        scheduler.runScheduled();
        assertEquals(Long.valueOf(55000L), positions.values.get("one"));
        controller.release();
    }

    private static List<VodEpisode> episodes() {
        return Arrays.asList(
                new VodEpisode("one", 1, "第一集", "https://host/one.mp4", 300000L,
                        1920, 1080, "h264", "aac", 1),
                new VodEpisode("two", 2, "第二集", "https://host/two.mp4", 300000L,
                        1920, 1080, "h264", "aac", 2));
    }
}

final class FakeEngine implements LegacyVodPlayerController.Engine {
    LegacyVodPlayerController.Engine.Listener listener;
    long position;
    long duration;
    boolean playing = true;
    long preparedPosition;
    int retryCount;
    boolean released;
    @Override public void setListener(LegacyVodPlayerController.Engine.Listener listener) { this.listener = listener; }
    @Override public void prepare(String url, long startPositionMs) { preparedPosition = startPositionMs; position = startPositionMs; }
    @Override public long position() { return position; }
    @Override public long duration() { return duration; }
    @Override public boolean isPlaying() { return playing; }
    @Override public void play() { playing = true; }
    @Override public void pause() { playing = false; }
    @Override public void seekTo(long positionMs) { position = positionMs; }
    @Override public void retry() { retryCount++; }
    @Override public void release() { released = true; }
}

final class FakePositions implements LegacyVodPlayerController.PositionStore {
    final Map<String, Long> values = new HashMap<String, Long>();
    @Override public Long positionFor(String id) { return values.get(id); }
    @Override public void save(String id, long position) { values.put(id, position); }
    @Override public void commit(String id, long position) { values.put(id, position); }
    @Override public void remove(String id) { values.remove(id); }
}

final class FakeScheduler implements LegacyVodPlayerController.Scheduler {
    Runnable runnable;
    boolean cancelled;
    @Override public void schedule(Runnable value, long delayMs) { runnable = value; }
    @Override public void cancel() { cancelled = true; runnable = null; }
    void runScheduled() { Runnable value = runnable; runnable = null; value.run(); }
}
