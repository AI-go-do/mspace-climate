package kr.ac.chosun.mspace.climate.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.application.StudentSimulator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 가상 학생을 따로 스레드에서 돌리는 StudentSimRunner */
class StudentSimRunnerTest {

    final MutableClock clock = new MutableClock(Instant.parse("2026-11-12T05:00:00Z"));

    /** tick만 기록하거나 실패하는 시뮬레이터 (core 없이) */
    static class Recording extends StudentSimulator {
        final List<Instant> ticks = new ArrayList<>();
        RuntimeException fail;

        Recording() {
            super(null, null, List.of(), Map.of(2, new int[] {2, 3}), StudentSimulator.Settings.defaults(),
                    ZoneId.of("Asia/Seoul"), 1);
        }

        @Override
        public void tick(Instant now) {
            if (fail != null) {
                throw fail;
            }
            ticks.add(now);
        }
    }

    @Test
    @DisplayName("한 바퀴는 지금 시계 시각으로 돈다")
    void tickUsesClock() {
        var sim = new Recording();
        try (var runner = new StudentSimRunner(sim, clock, 10)) {
            runner.tick();
            clock.advance(java.time.Duration.ofSeconds(10));
            runner.tick();
        }
        assertThat(sim.ticks).containsExactly(Instant.parse("2026-11-12T05:00:00Z"), Instant.parse("2026-11-12T05:00:10Z"));
    }

    @Test
    @DisplayName("한 바퀴가 실패해도(core 오류) 예외를 밖으로 던지지 않아 다음 바퀴가 계속 돈다")
    void failureDoesNotStopLoop() {
        var sim = new Recording();
        try (var runner = new StudentSimRunner(sim, clock, 10)) {
            sim.fail = new IllegalStateException("core 503");
            assertThatCode(runner::tick).doesNotThrowAnyException();
            sim.fail = null;
            runner.tick();
            assertThat(runner.students()).isSameAs(sim);
        }
        assertThat(sim.ticks).hasSize(1);
    }
}
