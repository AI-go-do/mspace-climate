package kr.ac.chosun.mspace.climate.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.Sample;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 센서 값 받기: 겹친 eventId·늦은 값·미래 시각·범위 밖 값·재실 순서 */
class ClimateStoreTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z");

    final MutableClock clock = new MutableClock(T0);
    final ClimateStore store = new ClimateFixture(clock).store;

    static SensorReading co2(String id, int room, Integer ppm, Double t, Double h, Instant at) {
        return new SensorReading(id, room, "CO2", null, ppm, t, h, at);
    }

    static SensorReading occ(String id, int room, Boolean occupied, Instant at) {
        return new SensorReading(id, room, "OCCUPANCY", occupied, null, null, null, at);
    }

    /** 그 시각에 받은 것처럼(시계를 맞추고) 넣는다 */
    boolean accept(SensorReading r) {
        if (r.observedAt() != null && r.observedAt().isAfter(clock.instant())) {
            clock.set(r.observedAt());
        }
        return store.accept(r);
    }

    List<Double> values(int room, Metric m) {
        return store.view(room).history().get(m).stream().map(Sample::value).toList();
    }

    @Test
    @DisplayName("모르는 방, 같은 eventId 두 번은 받지 않는다. eventId가 없으면 매번 받는다")
    void unknownRoomAndDuplicates() {
        assertThat(accept(co2("a", 9, 700, 24.0, 45.0, T0))).isFalse();
        assertThat(accept(co2("a", 1, 700, 24.0, 45.0, T0))).isTrue();
        assertThat(accept(co2("a", 1, 900, 24.0, 45.0, T0.plusSeconds(60)))).isFalse();
        assertThat(accept(co2(null, 1, 710, null, null, T0.plusSeconds(120)))).isTrue();
        assertThat(accept(co2(" ", 1, 720, null, null, T0.plusSeconds(180)))).isTrue();
        assertThat(values(1, Metric.CO2)).containsExactly(700.0, 710.0, 720.0);
    }

    @Test
    @DisplayName("범위 밖 값(CO2 0~10000, 온도 -40~85, 습도 0~100)은 그 지표만 버리고, 다 버려지면 false")
    void ranges() {
        assertThat(accept(co2("r1", 1, 10_000, 85.0, 100.0, T0))).isTrue();
        assertThat(accept(co2("r2", 1, 10_001, 86.0, 101.0, T0.plusSeconds(60)))).isFalse();
        assertThat(accept(co2("r3", 1, -1, -41.0, -1.0, T0.plusSeconds(120)))).isFalse();
        assertThat(accept(co2("r4", 1, -1, 22.0, null, T0.plusSeconds(180)))).isTrue();
        assertThat(values(1, Metric.CO2)).containsExactly(10_000.0);
        assertThat(values(1, Metric.TEMPERATURE)).containsExactly(85.0, 22.0);
        assertThat(store.view(1).envAt()).isEqualTo(T0.plusSeconds(180));
    }

    @Test
    @DisplayName("관측 시각이 없거나 30초 넘게 미래면 받은 시각으로 바꾼다")
    void timestamps() {
        store.accept(co2("t1", 1, 700, null, null, null));
        store.accept(co2("t2", 2, 700, null, null, T0.plus(Duration.ofHours(1))));

        assertThat(store.view(1).history().get(Metric.CO2).get(0).at()).isEqualTo(T0);
        assertThat(store.view(2).history().get(Metric.CO2).get(0).at()).isEqualTo(T0);
    }

    @Test
    @DisplayName("재실: 늦게 온 옛 신호는 지금 상태를 덮지 않고, 상태가 바뀔 때만 '언제부터'가 바뀐다")
    void occupancyOrder() {
        assertThat(accept(occ("o1", 1, true, T0))).isTrue();
        assertThat(accept(occ("o2", 1, true, T0.plusSeconds(60)))).isTrue();
        assertThat(store.view(1).occupiedSince()).isEqualTo(T0);

        accept(occ("o3", 1, false, T0.plusSeconds(120)));
        accept(occ("o4", 1, true, T0.plusSeconds(90)));   // 늦게 온 옛 값

        assertThat(store.view(1).occupied()).isFalse();
        assertThat(store.view(1).occupiedSince()).isEqualTo(T0.plusSeconds(120));
        assertThat(store.view(1).lastSignalAt()).isEqualTo(T0.plusSeconds(120));
    }

    @Test
    @DisplayName("재실 값이 비었거나 모르는 종류는 공기 기록이 아니다")
    void otherKinds() {
        assertThat(accept(occ("x1", 1, null, T0))).isFalse();
        assertThat(accept(new SensorReading("x2", 1, "NOISE", null, 50, null, null, T0))).isFalse();
        assertThat(store.view(1).history().get(Metric.CO2)).isEmpty();
        assertThat(store.view(9)).isNull();
    }

    @Test
    @DisplayName("core 방 현황으로 넣는 재실은 없는 방이면 무시하고, 같은 값이면 '언제부터'를 그대로 둔다")
    void setOccupancy() {
        store.setOccupancy(9, true, T0);
        store.setOccupancy(1, true, T0);
        store.setOccupancy(1, true, T0.plusSeconds(60));
        store.setAuto(9, false);
        store.restore(9, Metric.CO2, List.of(new Sample(T0, 1)), true);

        assertThat(store.view(1).occupiedSince()).isEqualTo(T0);
        assertThat(store.roomIds()).containsExactly(1, 2, 3);
    }
}
