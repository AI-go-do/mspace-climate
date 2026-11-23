package kr.ac.chosun.mspace.climate.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.appliance.ApplianceKind;
import kr.ac.chosun.mspace.climate.appliance.VirtualAppliance;
import kr.ac.chosun.mspace.climate.application.RoomSimulator;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.Sample;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 1초마다 시뮬레이션 값을 넣는 SimFeeder: 기록 채우기, 재실·기기 반영, 실제 값 우선, 바깥 알리기 실패 */
class SimFeederTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z"); // 14시 KST, 손님이 오는 시간
    static final RoomSimulator.Visitors VISITORS =
            new RoomSimulator.Visitors(Map.of(2, new int[] {3, 4}), 0, 10, 30, 60);

    MutableClock clock = new MutableClock(T0);

    record Out(int room, boolean accepted, boolean virtual) {
    }

    SimFeeder feeder(ClimateFixture f, long seed) {
        var sim = new RoomSimulator(Map.of(1, 4, 2, 4), 1_000_000, ZoneId.of("Asia/Seoul"), seed, VISITORS);
        return new SimFeeder(sim, f.intake, f.store, f.facade, List.of(1, 2), 30, 60, clock);
    }

    void runSeconds(SimFeeder feeder, int seconds) {
        for (int s = 0; s < seconds; s++) {
            clock.advance(Duration.ofSeconds(1));
            feeder.tick();
        }
    }

    @Test
    @DisplayName("켜질 때 지난 30분을 1분 간격으로 조용히 채운다: 기록은 남고 화면 알림·바깥 알리기는 없다")
    void backfillIsQuiet() {
        var f = new ClimateFixture(clock);
        var feeder = feeder(f, 1);
        List<Out> out = new ArrayList<>();
        feeder.setOutbound((s, at, accepted, virtual) -> out.add(new Out(s.roomId(), accepted, virtual)));

        feeder.backfill();

        List<Sample> co2 = f.store.view(1).history().get(Metric.CO2);
        assertThat(co2).hasSize(30);
        assertThat(co2.get(0).at()).isEqualTo(T0.minus(Duration.ofMinutes(30)));
        assertThat(co2.get(29).at()).isEqualTo(T0.minus(Duration.ofMinutes(1)));
        assertThat(f.pushed).isEmpty();
        assertThat(out).isEmpty();
    }

    @Test
    @DisplayName("1초마다 방마다 값을 넣고 화면(SIM)·바깥에 알린다. 가상 방(2번)은 virtual, 처음 한 번 재실 값도 넣는다")
    void tickFeedsEveryRoom() {
        var f = new ClimateFixture(clock);
        var feeder = feeder(f, 1);
        List<Out> out = new ArrayList<>();
        feeder.setOutbound((s, at, accepted, virtual) -> out.add(new Out(s.roomId(), accepted, virtual)));

        runSeconds(feeder, 3);

        assertThat(out).hasSize(6).contains(new Out(1, true, false), new Out(2, true, true));
        assertThat(f.pushed).containsOnly("1:SIM", "2:SIM").hasSize(6);
        assertThat(f.store.view(2).occupied()).isNotNull();   // 가상 방은 시뮬레이션이 재실을 정한다
        assertThat(f.store.view(1).occupied()).isNull();      // 실제 방은 core 재실만 따른다(아직 모름)
        assertThat(f.intake.simRooms()).containsExactlyInAnyOrder(1, 2);
    }

    @Test
    @DisplayName("실제 센서 값이 막 들어온 방은 시뮬레이션 값을 버린다(accepted=false)")
    void liveRoomRejectsSim() {
        var f = new ClimateFixture(clock);
        var feeder = feeder(f, 1);
        List<Out> out = new ArrayList<>();
        feeder.setOutbound((s, at, accepted, virtual) -> out.add(new Out(s.roomId(), accepted, virtual)));
        f.intake.direct(ClimateFixture.co2("mqtt-1", 1, 700, 24, 45, clock.instant()));

        runSeconds(feeder, 2);

        assertThat(out).contains(new Out(1, false, false)).doesNotContain(new Out(1, true, false));
        assertThat(f.store.view(1).history().get(Metric.CO2)).extracting(Sample::value).containsOnly(700.0);
    }

    @Test
    @DisplayName("바깥(core) 알리기가 실패해도 다른 방 값은 계속 들어간다")
    void outboundFailureDoesNotStopFeeding() {
        var f = new ClimateFixture(clock);
        var feeder = feeder(f, 1);
        feeder.setOutbound((s, at, accepted, virtual) -> {
            throw new IllegalStateException("core 꺼짐");
        });

        runSeconds(feeder, 2);

        assertThat(f.pushed).hasSize(4);   // 2초 × 2개 방 모두 화면에는 갔다
        assertThat(f.store.view(2).history().get(Metric.CO2)).hasSize(1); // 같은 분은 평균 한 칸
    }

    @Test
    @DisplayName("core가 1번 방에 사람이 있다고 하면 사람 없는 같은 시뮬레이션보다 CO2가 오른다")
    void occupancyFromStoreRaisesCo2() {
        var empty = new ClimateFixture(new MutableClock(T0));
        var busy = new ClimateFixture(new MutableClock(T0));
        busy.store.setOccupancy(1, true, T0);
        double co2Empty = lastCo2AfterMinutes(empty, 20);
        double co2Busy = lastCo2AfterMinutes(busy, 20);

        assertThat(co2Busy).isGreaterThan(co2Empty + 30);
    }

    @Test
    @DisplayName("오디가 켠 에어컨(냉방 18도)은 시뮬레이션 온도를 실제로 내린다")
    void airconCoolsSimulation() {
        var off = new ClimateFixture(new MutableClock(T0), List.of(new VirtualAppliance("ac-1", 1, ApplianceKind.AIRCON)));
        var on = new ClimateFixture(new MutableClock(T0), List.of(new VirtualAppliance("ac-1", 1, ApplianceKind.AIRCON)));
        on.facade.cool(1, 18, "테스트");

        double tOff = lastTempAfterMinutes(off, 20);
        double tOn = lastTempAfterMinutes(on, 20);

        assertThat(tOn).isLessThan(tOff - 0.5);
    }

    @Test
    @DisplayName("시연용 상황은 있는 방에만 일으킨다(없는 방이면 false)")
    void triggerOnlyKnownRoom() {
        var feeder = feeder(new ClimateFixture(clock), 1);
        feeder.backfill();

        assertThat(feeder.trigger(1, RoomSimulator.Event.HEAT)).isTrue();
        assertThat(feeder.trigger(9, RoomSimulator.Event.HEAT)).isFalse();
        assertThat(feeder.simulator().read()).extracting(RoomSimulator.State::event).contains("HEAT");
    }

    private double lastCo2AfterMinutes(ClimateFixture f, int minutes) {
        return last(f, minutes, Metric.CO2);
    }

    private double lastTempAfterMinutes(ClimateFixture f, int minutes) {
        return last(f, minutes, Metric.TEMPERATURE);
    }

    /** 같은 seed로 1분 간격 tick(dt 1분)을 돌려 마지막 값을 본다 */
    private double last(ClimateFixture f, int minutes, Metric m) {
        var sim = new RoomSimulator(Map.of(1, 4), 1_000_000, ZoneId.of("Asia/Seoul"), 7);
        var feeder = new SimFeeder(sim, f.intake, f.store, f.facade, List.of(1), 0, 60, f.clock);
        for (int i = 0; i <= minutes; i++) {
            feeder.tick();
            f.clock.advance(Duration.ofMinutes(1));
        }
        List<Sample> h = f.store.view(1).history().get(m);
        return h.get(h.size() - 1).value();
    }
}
