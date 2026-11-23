package kr.ac.chosun.mspace.climate.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.application.LabReplay;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.Sample;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 실습실 센서가 멈췄을 때 1주 전 녹화를 지금 시각에 맞춰 넣는 ReplayFeeder */
class ReplayFeederTest {

    // 수요일 16:00 KST. 녹화는 1주 전 같은 요일·시각(11/5)
    static final Instant NOW = Instant.parse("2026-11-12T07:00:00Z");

    final MutableClock clock = new MutableClock(NOW);

    static LabReplay replay(String... rows) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(("minute_utc,spot,co2,temperature,humidity\n" + String.join("\n", rows) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        return LabReplay.load(new ByteArrayInputStream(out.toByteArray()));
    }

    @Test
    @DisplayName("켜질 때 지난 3분 + 지금 분을 조용히 채운다: 기록은 4칸, 화면 알림은 없다")
    void backfillQuietly() throws Exception {
        var f = new ClimateFixture(clock);
        var lab = replay("2026-11-05T06:57,앞,801,23.0,40", "2026-11-05T06:58,앞,802,23.0,40",
                "2026-11-05T06:59,앞,803,23.0,40", "2026-11-05T07:00,앞,804,23.0,40");
        var feeder = new ReplayFeeder(lab, f.intake, Map.of("앞", 1), 3, clock);

        feeder.backfill();

        assertThat(f.store.view(1).history().get(Metric.CO2)).extracting(Sample::value)
                .containsExactly(801.0, 802.0, 803.0, 804.0);
        assertThat(f.pushed).isEmpty();
        assertThat(f.intake.replayRooms()).containsExactly(1);
    }

    @Test
    @DisplayName("1분마다 지금 분의 녹화 값을 넣고 화면에 REPLAY로 알린다")
    void tickPublishes() throws Exception {
        var f = new ClimateFixture(clock);
        var feeder = new ReplayFeeder(replay("2026-11-05T07:01,앞,950,24.0,41"), f.intake, Map.of("앞", 1), 0, clock);
        clock.advance(Duration.ofMinutes(1));

        feeder.tick();

        assertThat(f.pushed).containsExactly("1:REPLAY");
        assertThat(f.store.view(1).history().get(Metric.CO2).get(0).value()).isEqualTo(950.0);
    }

    @Test
    @DisplayName("실제 센서 값이 10분 안에 왔던 방은 녹화를 넣지 않는다. 10분이 지나면 다시 넣는다")
    void liveSensorWins() throws Exception {
        var f = new ClimateFixture(clock);
        var feeder = new ReplayFeeder(replay("2026-11-05T07:05,앞,950,24.0,41", "2026-11-05T07:11,앞,960,24.0,41"),
                f.intake, Map.of("앞", 1), 0, clock);
        f.intake.direct(ClimateFixture.co2("mqtt-1", 1, 600, 22, 40, NOW));

        clock.set(NOW.plus(Duration.ofMinutes(5)));
        feeder.tick();
        assertThat(f.pushed).containsExactly("1:REAL");

        clock.set(NOW.plus(Duration.ofMinutes(11)));
        feeder.tick();
        assertThat(f.pushed).containsExactly("1:REAL", "1:REPLAY");
    }

    @Test
    @DisplayName("같은 분에 여러 자리 녹화가 있으면 번호 큰 방부터 넣고 실제 센서 방(1번)을 마지막에 넣는다")
    void realRoomLast() throws Exception {
        var f = new ClimateFixture(clock);
        var feeder = new ReplayFeeder(replay("2026-11-05T07:00,앞,700,23.0,40", "2026-11-05T07:00,뒤,900,23.0,40"),
                f.intake, Map.of("앞", 1, "뒤", 3), 0, clock);

        feeder.tick();

        assertThat(f.pushed).containsExactly("3:REPLAY", "1:REPLAY");
    }
}
