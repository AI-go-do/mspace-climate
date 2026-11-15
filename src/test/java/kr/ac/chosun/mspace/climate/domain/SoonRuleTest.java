package kr.ac.chosun.mspace.climate.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** "곧 넘음" 보조 규칙 (README 예측 모델 비교 31판, application.yml climate.soon) */
class SoonRuleTest {

    static final Instant NOW = Instant.parse("2026-11-12T06:00:50Z");
    static final MetricRule CO2 = new MetricRule(null, 1000.0, 150, 400, true, null);
    static final Baseline BASE = new Baseline(800.0, 60.0, null, 1000.0, 500, false, "HOUR");
    static final SoonRule RULE = new SoonRule(20, 3, 5, 7);

    final AnomalyDetector detector = new AnomalyDetector(Duration.ofMinutes(10), Duration.ofMinutes(20), RULE);
    final AnomalyDetector plain = new AnomalyDetector(Duration.ofMinutes(10), Duration.ofMinutes(20));

    /** 1분 값: 오래된 것부터 */
    static List<Sample> minutes(double... values) {
        List<Sample> out = new ArrayList<>();
        Instant last = NOW.minusSeconds(50);
        for (int i = 0; i < values.length; i++) {
            out.add(new Sample(last.minus(Duration.ofMinutes(values.length - 1 - i)), values[i]));
        }
        return out;
    }

    static Forecast flat() {
        return new Forecast(0.2, null, null, List.of(), Forecast.GRU);
    }

    @Test
    @DisplayName("980ppm 넘게 3분(평균) 머물고 내려가지 않으면, 예측선이 1000에 안 닿아도 미리 알린다")
    void nearForThreeMinutesRaisesSoon() {
        // given: 970 → 985 근처에 머묾 (3분 평균 매분 980 이상)
        List<Sample> h = minutes(970, 978, 983, 985, 984, 986, 985);

        // when
        List<Finding> found = detector.detect(Metric.CO2, h, BASE, flat(), CO2, NOW);

        // then
        assertThat(found).extracting(Finding::kind).containsExactly(Finding.Kind.RISING_SOON);
        assertThat(found.get(0).message()).contains("3분째");
        assertThat(plain.detect(Metric.CO2, h, BASE, flat(), CO2, NOW)).isEmpty();
    }

    @Test
    @DisplayName("980 위가 2분뿐이거나 내려가는 중이면 알리지 않는다")
    void nearTooShortOrFalling() {
        // given: 마지막 2분만 3분 평균 980 이상
        List<Sample> shortStay = minutes(950, 960, 970, 990, 995);
        // given: 980 위에 머물지만 내려가는 중
        List<Sample> stay = minutes(990, 990, 990, 990, 990, 990);
        Forecast falling = new Forecast(-1.0, null, null, List.of(), Forecast.GRU);

        // when / then
        assertThat(detector.detect(Metric.CO2, shortStay, BASE, flat(), CO2, NOW)).isEmpty();
        assertThat(detector.detect(Metric.CO2, stay, BASE, falling, CO2, NOW)).isEmpty();
    }

    @Test
    @DisplayName("1분 5ppm 넘게 급상승 중이면 7분 안에 닿을 때만 미리 알린다 (멀리 본 급상승은 거름)")
    void steepRiseOnlyWhenClose() {
        // given: 1분 12ppm씩 오르는 수업 시작 급상승
        List<Sample> h = minutes(800, 812, 824, 836, 848, 860, 872, 884, 896, 908);
        Forecast far = new Forecast(12.0, 9, Forecast.Boundary.UPPER, List.of(), Forecast.GRU);
        Forecast close = new Forecast(12.0, 6, Forecast.Boundary.UPPER, List.of(), Forecast.GRU);

        // when / then
        assertThat(detector.detect(Metric.CO2, h, BASE, far, CO2, NOW)).isEmpty();
        assertThat(plain.detect(Metric.CO2, h, BASE, far, CO2, NOW)).extracting(Finding::kind)
                .containsExactly(Finding.Kind.RISING_SOON);
        assertThat(detector.detect(Metric.CO2, h, BASE, close, CO2, NOW)).extracting(Finding::kind)
                .containsExactly(Finding.Kind.RISING_SOON);
    }

    @Test
    @DisplayName("위 경계가 고정이 아닌 지표(온도 등)에는 보조 규칙을 쓰지 않는다")
    void onlyFixedUpper() {
        // given: 경계 1000이 기준선 경계(고정 아님)
        MetricRule notFixed = new MetricRule(null, 1000.0, 150, 400, false, null);
        List<Sample> h = minutes(985, 985, 985, 985, 985);

        // when / then
        assertThat(detector.detect(Metric.CO2, h, BASE, flat(), notFixed, NOW)).isEmpty();
    }
}
