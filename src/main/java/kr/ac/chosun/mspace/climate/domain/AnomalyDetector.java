package kr.ac.chosun.mspace.climate.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 이상 탐지. 경계에 닿은 뒤가 아니라 닿기 전에(lead 안에) 알리는 것이 핵심이다 (재웅 11/12).
 * <ul>
 *   <li>OVER·UNDER: 이미 경계 밖</li>
 *   <li>RISING_SOON·FALLING_SOON: 지금 추세면 lead분(기본 10분) 안에 경계에 닿음</li>
 *   <li>SPIKE: 1분 사이 크게 뜀 (센서 이상 후보)</li>
 *   <li>STUCK: stuck분(기본 20분) 동안 값이 하나도 안 바뀜 (센서 멈춤 후보)</li>
 * </ul>
 * 끊김(OFFLINE)은 방 단위라 ClimateAgent가 본다.
 */
public final class AnomalyDetector {

    /** near 규칙의 평균 길이(예측선 출발점과 같은 3분) */
    static final int NEAR_AVG_MINUTES = 3;

    private final Duration lead;
    private final Duration stuck;
    private final SoonRule soon;

    public AnomalyDetector(Duration lead, Duration stuck) {
        this(lead, stuck, SoonRule.NONE);
    }

    public AnomalyDetector(Duration lead, Duration stuck, SoonRule soon) {
        this.lead = lead;
        this.stuck = stuck;
        this.soon = soon == null ? SoonRule.NONE : soon;
    }

    public List<Finding> detect(Metric metric, List<Sample> recent, Baseline b, Forecast f, MetricRule rule,
                                Instant now) {
        List<Finding> out = new ArrayList<>();
        if (recent.isEmpty()) {
            return out;
        }
        Sample last = recent.get(recent.size() - 1);
        double v = last.value();
        String name = label(metric);
        boolean fixed = rule != null && rule.fixedUpper() && b.upper() != null;
        if (fixed && soon.steep() && f.etaMinutes() != null && f.towards() == Forecast.Boundary.UPPER
                && f.slopePerMinute() > soon.steepSlope() && f.etaMinutes() > soon.steepEta()) {
            f = new Forecast(f.slopePerMinute(), null, null, f.points(), f.method());
        }
        if (b.upper() != null && v >= b.upper()) {
            out.add(new Finding(Finding.Kind.OVER, metric,
                    "%s %s%s, 이 방 기준 %s%s를 넘었어요".formatted(name, metric.format(v), metric.unit(), metric.format(b.upper()), metric.unit()),
                    0));
        } else if (b.lower() != null && v <= b.lower()) {
            out.add(new Finding(Finding.Kind.UNDER, metric,
                    "%s %s%s, 이 방 기준 %s%s보다 낮아요".formatted(name, metric.format(v), metric.unit(), metric.format(b.lower()), metric.unit()),
                    0));
        } else if (f.etaMinutes() != null && f.etaMinutes() <= lead.toMinutes()) {
            boolean up = f.towards() == Forecast.Boundary.UPPER;
            out.add(new Finding(up ? Finding.Kind.RISING_SOON : Finding.Kind.FALLING_SOON, metric,
                    "%s가 1분에 %s%s씩 %s 중이에요. %d분 뒤 이 방 기준 %s%s에 닿을 것 같아요".formatted(name,
                            metric.formatRate(f.slopePerMinute()), metric.unit(), up ? "오르는" : "내리는", f.etaMinutes(),
                            metric.format(up ? b.upper() : b.lower()), metric.unit()),
                    f.etaMinutes()));
        } else if (fixed && soon.near() && f.slopePerMinute() >= 0 && staysNear(recent, b.upper() - soon.nearBand(), now)) {
            out.add(new Finding(Finding.Kind.RISING_SOON, metric,
                    "%s %s%s, 기준 %s%s 바로 밑에 %d분째 머물러요. 곧 넘을 것 같아요".formatted(name, metric.format(v), metric.unit(),
                            metric.format(b.upper()), metric.unit(), soon.nearMinutes()),
                    (int) lead.toMinutes()));
        }
        if (recent.size() >= 2) {
            Sample prev = recent.get(recent.size() - 2);
            boolean adjacent = Duration.between(prev.at(), last.at()).toMinutes() <= 2;
            if (adjacent && Math.abs(v - prev.value()) > rule.spikeJump()) {
                out.add(new Finding(Finding.Kind.SPIKE, metric,
                        "%s가 1분 사이 %s%s → %s%s로 튀었어요. 센서를 확인해 주세요".formatted(name, metric.format(prev.value()),
                                metric.unit(), metric.format(v), metric.unit()), null));
            }
        }
        Instant from = now.minus(stuck);
        List<Sample> window = recent.stream().filter(s -> !s.at().isBefore(from)).toList();
        if (rule.checksStuck() && window.size() >= stuck.toMinutes() / 2 && window.stream().allMatch(s -> s.value() == v)
                && !window.get(0).at().isAfter(from.plus(Duration.ofMinutes(5)))) {
            out.add(new Finding(Finding.Kind.STUCK, metric,
                    "%s가 %d분째 %s%s 그대로예요. 센서가 멈췄을 수 있어요".formatted(name, stuck.toMinutes(), metric.format(v),
                            metric.unit()), null));
        }
        return out;
    }

    /** 최근 nearMinutes분 동안 매분 "그때까지 3분 평균"이 floor 이상이었나 */
    boolean staysNear(List<Sample> recent, double floor, Instant now) {
        for (int k = 0; k < soon.nearMinutes(); k++) {
            Instant to = now.minus(Duration.ofMinutes(k));
            Instant from = to.minus(Duration.ofMinutes(NEAR_AVG_MINUTES));
            double sum = 0;
            int n = 0;
            for (int i = recent.size() - 1; i >= 0; i--) {
                Sample s = recent.get(i);
                if (!s.at().isAfter(from)) {
                    break;
                }
                if (!s.at().isAfter(to)) {
                    sum += s.value();
                    n++;
                }
            }
            if (n == 0 || sum / n < floor) {
                return false;
            }
        }
        return true;
    }

    public static String label(Metric m) {
        return switch (m) {
            case CO2 -> "CO2";
            case TEMPERATURE -> "온도";
            case HUMIDITY -> "습도";
        };
    }

}
