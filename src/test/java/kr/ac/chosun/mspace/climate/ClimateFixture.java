package kr.ac.chosun.mspace.climate;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import kr.ac.chosun.mspace.climate.appliance.Appliance;
import kr.ac.chosun.mspace.climate.appliance.ClimateFacade;
import kr.ac.chosun.mspace.climate.application.AlertLog;
import kr.ac.chosun.mspace.climate.application.ClimateAgent;
import kr.ac.chosun.mspace.climate.application.ClimateProperties;
import kr.ac.chosun.mspace.climate.application.ClimateStore;
import kr.ac.chosun.mspace.climate.application.DecisionBook;
import kr.ac.chosun.mspace.climate.application.ReadingIntake;
import kr.ac.chosun.mspace.climate.application.RoomAnalyzer;
import kr.ac.chosun.mspace.climate.application.RoomDeriver;
import kr.ac.chosun.mspace.climate.application.SensorReading;
import kr.ac.chosun.mspace.climate.domain.AnomalyDetector;
import kr.ac.chosun.mspace.climate.domain.BaselineCalculator;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.MetricRule;
import kr.ac.chosun.mspace.climate.domain.TrendForecaster;

/** 테스트에서 실제 store·판단·받기(intake)를 한 번에 조립한다. 가짜(mock) 없이 진짜 객체로 동작을 본다 */
public final class ClimateFixture {

    public final MutableClock clock;
    public final ClimateProperties props;
    public final ClimateStore store;
    public final ClimateFacade facade;
    public final AlertLog alerts;
    public final DecisionBook decisions;
    public final RoomAnalyzer analyzer;
    public final ClimateAgent agent;
    public final ReadingIntake intake;
    /** intake가 화면에 알린 값: "방:출처" */
    public final List<String> pushed = new ArrayList<>();

    public ClimateFixture(MutableClock clock, Collection<Appliance> appliances) {
        this.clock = clock;
        this.props = new ClimateProperties(Map.of(1, "1번 방", 2, "2번 방", 3, "3번 방"), Duration.ofDays(7), 2.5, 30,
                Duration.ofMinutes(30), 5, Duration.ofMinutes(15), Duration.ofMinutes(20), Duration.ofMinutes(10),
                Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ofMinutes(30),
                Map.of(Metric.CO2, new MetricRule(null, 1000.0, 150, 400, false, null),
                        Metric.TEMPERATURE, new MetricRule(18.0, 28.0, 1.5, 4, false, null),
                        Metric.HUMIDITY, new MetricRule(30.0, 70.0, 8, 20, false, null)),
                new ClimateProperties.Comfort(24, 26, 20, 22), List.of(), null, null, null);
        this.store = new ClimateStore(props, clock);
        this.facade = new ClimateFacade(appliances, props.holdManual(), 100, clock);
        this.alerts = new AlertLog(props.alertEvery(), 100, a -> { }, clock);
        this.decisions = new DecisionBook(50);
        this.analyzer = new RoomAnalyzer(props, new BaselineCalculator(ZoneId.of("Asia/Seoul"), 2.5, 30),
                new TrendForecaster(Duration.ofMinutes(30), 5),
                new AnomalyDetector(Duration.ofMinutes(15), Duration.ofMinutes(20)), clock);
        this.agent = new ClimateAgent(store, analyzer, facade, alerts, props, clock, decisions, false);
        this.intake = new ReadingIntake(store, new RoomDeriver(0, null), agent,
                (r, src) -> pushed.add(r.roomId() + ":" + src), clock);
    }

    public ClimateFixture(MutableClock clock) {
        this(clock, List.of());
    }

    public static SensorReading co2(String id, int room, int ppm, double temp, double hum, java.time.Instant at) {
        return new SensorReading(id, room, "CO2", null, ppm, temp, hum, at);
    }
}
