package kr.ac.chosun.mspace.climate.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.adapter.in.web.LiveFeed;
import kr.ac.chosun.mspace.climate.adapter.out.CoreRoomStatus;
import kr.ac.chosun.mspace.climate.adapter.out.SnapshotFile;
import kr.ac.chosun.mspace.climate.domain.Metric;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 1분 판단·5분 저장을 묶는 ClimateScheduler */
class ClimateSchedulerTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z");

    @TempDir
    Path dir;

    static class RecordingFeed extends LiveFeed {
        final List<String> events = new ArrayList<>();

        @Override
        public void publish(String name, Object data) {
            events.add(name);
        }
    }

    @Test
    @DisplayName("한 바퀴: core 재실을 먼저 읽고 판단한 뒤 화면에 tick을 알린다. 저장한 기록은 다시 켤 때 불러온다")
    void tickThenSaveAndLoad() throws Exception {
        HttpServer core = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        core.createContext("/api/rooms/status", ex -> {
            byte[] out = "{\"rooms\":[{\"roomId\":1,\"presence\":\"OCCUPIED\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        core.start();
        try {
            var f = new ClimateFixture(new MutableClock(T0));
            var feed = new RecordingFeed();
            var status = new CoreRoomStatus("http://127.0.0.1:" + core.getAddress().getPort(), f.clock);
            var snap = new SnapshotFile(dir.toString());
            var scheduler = new ClimateScheduler(f.agent, snap, f.store, f.facade, f.alerts, status, feed, f.decisions);
            f.intake.direct(ClimateFixture.co2("e1", 1, 820, 24, 45, T0));

            scheduler.tick();
            scheduler.save();

            assertThat(f.store.view(1).occupied()).isTrue();
            assertThat(feed.events).containsExactly("tick");
            assertThat(dir.resolve("climate-state.json")).exists();

            var restarted = new ClimateFixture(new MutableClock(T0));
            new ClimateScheduler(restarted.agent, snap, restarted.store, restarted.facade, restarted.alerts, status,
                    new RecordingFeed(), restarted.decisions).load();
            assertThat(restarted.store.view(1).history().get(Metric.CO2)).hasSize(1);
        } finally {
            core.stop(0);
        }
    }
}
