package kr.ac.chosun.mspace.climate.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 1분 값 기록: 같은 분 평균, 늦은 값 버림, 보관 기간, 구간 읽기 */
class MetricHistoryTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z");

    @Test
    @DisplayName("같은 분에 두 번 오면 평균 한 칸, 분이 바뀌면 새 칸")
    void sameMinuteAverages() {
        var h = new MetricHistory(Duration.ofDays(7));
        h.add(T0.plusSeconds(5), 700);
        h.add(T0.plusSeconds(50), 800);
        h.add(T0.plusSeconds(61), 900);

        assertThat(h.size()).isEqualTo(2);
        assertThat(h.all()).extracting(Sample::value).containsExactly(750.0, 900.0);
        assertThat(h.latest().at()).isEqualTo(T0.plusSeconds(60));
    }

    @Test
    @DisplayName("마지막 분보다 오래된 값(늦게 온 것)은 버리고 false")
    void lateValueRejected() {
        var h = new MetricHistory(Duration.ofDays(7));
        assertThat(h.add(T0.plusSeconds(120), 700)).isTrue();

        assertThat(h.add(T0, 999)).isFalse();
        assertThat(h.all()).extracting(Sample::value).containsExactly(700.0);
    }

    @Test
    @DisplayName("보관 기간(여기선 10분)이 지난 칸은 지운다")
    void oldTrimmed() {
        var h = new MetricHistory(Duration.ofMinutes(10));
        for (int m = 0; m <= 15; m++) {
            h.add(T0.plusSeconds(60L * m), m);
        }

        assertThat(h.all().get(0).value()).isEqualTo(5.0);
        assertThat(h.size()).isEqualTo(11);
    }

    @Test
    @DisplayName("since: 그 분 이후(포함) 값만 시간 순서로, 비어 있으면 latest는 null")
    void since() {
        var h = new MetricHistory(Duration.ofDays(1));
        assertThat(h.latest()).isNull();
        for (int m = 0; m < 5; m++) {
            h.add(T0.plusSeconds(60L * m), m);
        }

        assertThat(h.since(T0.plusSeconds(150))).extracting(Sample::value).containsExactly(2.0, 3.0, 4.0);
        assertThat(h.since(T0.plusSeconds(3600))).isEmpty();
        assertThat(h.since(T0.minusSeconds(3600))).hasSize(5);
    }
}
