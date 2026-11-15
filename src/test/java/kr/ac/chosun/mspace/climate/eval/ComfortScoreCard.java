package kr.ac.chosun.mspace.climate.eval;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;
import kr.ac.chosun.mspace.climate.adapter.out.model.GruForecaster;
import kr.ac.chosun.mspace.climate.domain.AnomalyDetector;
import kr.ac.chosun.mspace.climate.domain.Baseline;
import kr.ac.chosun.mspace.climate.domain.BaselineCalculator;
import kr.ac.chosun.mspace.climate.domain.BlendForecaster;
import kr.ac.chosun.mspace.climate.domain.Finding;
import kr.ac.chosun.mspace.climate.domain.Forecast;
import kr.ac.chosun.mspace.climate.domain.Forecaster;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.MetricHistory;
import kr.ac.chosun.mspace.climate.domain.MetricRule;
import kr.ac.chosun.mspace.climate.domain.Sample;
import kr.ac.chosun.mspace.climate.domain.TrendForecaster;

/**
 * 온도·습도 채점 (재웅 11/16 "co2 말고도 온습도 다 실측이잖아"). CO2 채점({@link ForecastCompareCard})과 같은 방식:
 * 실습실 실측 1분 기록을 1분씩 흘리며 dev와 같은 기준선·예측(GRU 25% 직선, 습도는 직선)·이상 탐지를 돌리고,
 * 정답은 안전 한계(application.yml rules: 온도 18~28°C, 습도 30~70%)를 넘은 첫 분.
 * <ul>
 *   <li>미리 맞힘: 넘기 전 30분 안에 그 방향 알림(넘음·곧 넘음)이 갔다. 늦음: 넘은 뒤 5분 안. 놓침: 둘 다 아님</li>
 *   <li>미리 알림: 보낼 때 아직 한계 안이던 알림. 그 뒤 30분 안에 한계를 안 넘으면 헛알림</li>
 * </ul>
 * dev 알림은 방 기준선 경계(평균 ± 2.5×흩어짐, 한계 안으로 자름)에서 나가서 "평소와 다름"도 알린다. 그래서 한계 기준으로는 헛알림이 많을 수 있다.
 * 실행: {@code java -cp target/classes:target/test-classes:$(cat cp.txt) kr.ac.chosun.mspace.climate.eval.ComfortScoreCard [판]},
 * {@code -Ddata=<8주 파일>}이면 맞추기용 8주.
 */
public final class ComfortScoreCard {

    enum Dir { UP, DOWN }

    record Round(String name, Metric metric, Dir dir, double limit, MetricRule rule, kr.ac.chosun.mspace.climate.domain.SoonRule soon,
                 int lead) {

        Round(String name, Metric metric, Dir dir, double limit, MetricRule rule) {
            this(name, metric, dir, limit, rule, kr.ac.chosun.mspace.climate.domain.SoonRule.NONE, 10);
        }
    }

    public static void main(String[] args) throws IOException {
        String file = System.getProperty("data");
        Map<Integer, Map<Metric, TreeMap<Instant, Double>>> data;
        try (InputStream in = file == null ? ComfortScoreCard.class.getResourceAsStream("/replay/lab-1min.csv.gz")
                : java.nio.file.Files.newInputStream(java.nio.file.Path.of(file))) {
            data = ForecastCompareCard.load(in);
        }
        TrendForecaster trend = new TrendForecaster(Duration.ofMinutes(30), 5);
        GruForecaster gru = GruForecaster.load(ComfortScoreCard.class.getClassLoader(), trend, ForecastCompareCard.SEOUL, 3);
        Forecaster f = gru == null ? trend : new BlendForecaster(gru, trend, 0.25);
        MetricRule temp = new MetricRule(18.0, 28.0, 1.5, 4, false, false);
        MetricRule hum = new MetricRule(30.0, 70.0, 8, 20, false, false);
        MetricRule fixedHum = new MetricRule(30.0, 70.0, 8, 20, true, false);
        List<Round> rounds = List.of(
                new Round("T0 온도 28°C 넘음 (지금 dev)", Metric.TEMPERATURE, Dir.UP, 28, temp),
                new Round("T1 온도 18°C 밑 (지금 dev)", Metric.TEMPERATURE, Dir.DOWN, 18, temp),
                new Round("H0 습도 70% 넘음 (지금 dev)", Metric.HUMIDITY, Dir.UP, 70, hum),
                new Round("H1 습도 30% 밑 (지금 dev)", Metric.HUMIDITY, Dir.DOWN, 30, hum),
                new Round("H2 습도 70% 넘음, 위 경계를 70 고정", Metric.HUMIDITY, Dir.UP, 70, fixedHum),
                new Round("H3 H2 + 68% 넘게 3분 머물면", Metric.HUMIDITY, Dir.UP, 70, fixedHum, new kr.ac.chosun.mspace.climate.domain.SoonRule(2, 3, 0, 0), 10),
                new Round("H4 H2 + 67% 넘게 3분 머물면", Metric.HUMIDITY, Dir.UP, 70, fixedHum, new kr.ac.chosun.mspace.climate.domain.SoonRule(3, 3, 0, 0), 10),
                new Round("H5 H2 + 65% 넘게 3분 머물면", Metric.HUMIDITY, Dir.UP, 70, fixedHum, new kr.ac.chosun.mspace.climate.domain.SoonRule(5, 3, 0, 0), 10),
                new Round("H6 H2 + 미리 볼 시간 10→20분", Metric.HUMIDITY, Dir.UP, 70, fixedHum, kr.ac.chosun.mspace.climate.domain.SoonRule.NONE, 20),
                new Round("H7 H2 + 68% 넘게 1분 머물면", Metric.HUMIDITY, Dir.UP, 70, fixedHum, new kr.ac.chosun.mspace.climate.domain.SoonRule(2, 1, 0, 0), 10));
        System.out.println("| 판 | 넘음 | 미리 맞힘 | 늦음 | 놓침 | 미리 알림 | 헛알림 | 미리 맞힘률 | 미리 알림 정확도 | 균형 점수 | 몇 분 전(중앙) |");
        System.out.println("|---|---|---|---|---|---|---|---|---|---|---|");
        for (Round r : rounds) {
            if (args.length > 0 && !r.name().startsWith(args[0] + " ")) {
                continue;
            }
            int[] s = score(data, r, f);
            int crossings = s[0], early = s[1], late = s[2], missed = s[3], alerts = s[4], falseAlerts = s[5], lead = s[6];
            double rec = crossings == 0 ? 0 : 100.0 * early / crossings;
            double pre = alerts == 0 ? 0 : 100.0 * (alerts - falseAlerts) / alerts;
            double bal = rec + pre == 0 ? 0 : 2 * rec * pre / (rec + pre);
            System.out.printf("| %s | %d | %d | %d | %d | %d | %d | %.0f%% | %.0f%% | %.0f | %d분 |%n", r.name(), crossings, early, late,
                    missed, alerts, falseAlerts, rec, pre, bal, lead);
        }
    }

    static boolean beyond(Round r, double v) {
        return r.dir() == Dir.UP ? v >= r.limit() : v <= r.limit();
    }

    /** {넘음, 미리 맞힘, 늦음, 놓침, 미리 알림, 헛알림, 몇 분 전 중앙} */
    static int[] score(Map<Integer, Map<Metric, TreeMap<Instant, Double>>> data, Round r, Forecaster forecaster) {
        BaselineCalculator baselines = new BaselineCalculator(ForecastCompareCard.SEOUL, 2.5, 30);
        AnomalyDetector detector = new AnomalyDetector(Duration.ofMinutes(r.lead()), Duration.ofMinutes(20), r.soon());
        Duration every = Duration.ofMinutes(30);
        int crossings = 0, early = 0, late = 0, missed = 0, alerts = 0, falseAlerts = 0;
        List<Integer> leads = new ArrayList<>();
        for (var room : data.values()) {
            TreeMap<Instant, Double> own = room.get(r.metric());
            if (own == null || own.isEmpty()) {
                continue;
            }
            Map<Metric, MetricHistory> hist = new EnumMap<>(Metric.class);
            for (Metric m : Metric.values()) {
                hist.put(m, new MetricHistory(Duration.ofDays(7)));
            }
            List<Instant> sent = new ArrayList<>();
            List<Instant> pre = new ArrayList<>();
            Instant lastAlert = null;
            for (Instant now = own.firstKey(); !now.isAfter(own.lastKey()); now = now.plusSeconds(60)) {
                for (var m : room.entrySet()) {
                    Double v = m.getValue().get(now);
                    if (v != null) {
                        hist.get(m.getKey()).add(now, v);
                    }
                }
                Sample latest = hist.get(r.metric()).latest();
                if (latest == null || latest.at().plus(Duration.ofMinutes(10)).isBefore(now)) {
                    continue;
                }
                Instant at = now.plusSeconds(50);
                Map<Metric, List<Sample>> h = new EnumMap<>(Metric.class);
                hist.forEach((k, v) -> h.put(k, v.all()));
                List<Sample> c = h.get(r.metric());
                Baseline b = baselines.baseline(c, at, r.rule());
                Forecast f = forecaster.forecast(r.metric(), h, b, at);
                boolean hit = false;
                for (Finding x : detector.detect(r.metric(), c, b, f, r.rule(), at)) {
                    hit |= r.dir() == Dir.UP
                            ? x.kind() == Finding.Kind.OVER || x.kind() == Finding.Kind.RISING_SOON
                            : x.kind() == Finding.Kind.UNDER || x.kind() == Finding.Kind.FALLING_SOON;
                }
                if (hit && (lastAlert == null || !lastAlert.plus(every).isAfter(now))) {
                    lastAlert = now;
                    sent.add(now);
                    if (!beyond(r, latest.value())) {
                        pre.add(now);
                    }
                }
            }
            NavigableSet<Instant> highs = new TreeSet<>();
            own.forEach((t, v) -> {
                if (beyond(r, v)) {
                    highs.add(t);
                }
            });
            List<Instant> cross = new ArrayList<>();
            Instant lastHigh = null;
            for (Instant t : highs) {
                if (lastHigh == null || lastHigh.plus(Duration.ofMinutes(30)).isBefore(t)) {
                    cross.add(t);
                }
                lastHigh = t;
            }
            crossings += cross.size();
            for (Instant x : cross) {
                Instant before = sent.stream().filter(a -> !a.isBefore(x.minus(Duration.ofMinutes(30)))
                        && !a.isAfter(x.minusSeconds(60))).findFirst().orElse(null);
                if (before != null) {
                    early++;
                    leads.add((int) Duration.between(before, x).toMinutes());
                } else if (sent.stream().anyMatch(a -> !a.isBefore(x) && !a.isAfter(x.plus(Duration.ofMinutes(5))))) {
                    late++;
                    ForecastCompareCard.detail("늦음", x, own);
                } else {
                    missed++;
                    ForecastCompareCard.detail("놓침", x, own);
                }
            }
            alerts += pre.size();
            for (Instant a : pre) {
                if (highs.subSet(a, true, a.plus(Duration.ofMinutes(30)), true).isEmpty()) {
                    falseAlerts++;
                }
            }
        }
        leads.sort(Integer::compare);
        return new int[] {crossings, early, late, missed, alerts, falseAlerts, leads.isEmpty() ? 0 : leads.get(leads.size() / 2)};
    }
}
