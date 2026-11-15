package kr.ac.chosun.mspace.climate;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import kr.ac.chosun.mspace.climate.adapter.in.mqtt.MqttSensorClient;
import kr.ac.chosun.mspace.climate.adapter.in.scheduler.ReplayFeeder;
import kr.ac.chosun.mspace.climate.adapter.in.scheduler.SimFeeder;
import kr.ac.chosun.mspace.climate.adapter.in.web.LiveFeed;
import kr.ac.chosun.mspace.climate.adapter.in.web.LiveReading;
import kr.ac.chosun.mspace.climate.adapter.out.CoreAirAlertNotifier;
import kr.ac.chosun.mspace.climate.adapter.out.CoreRoomStatus;
import kr.ac.chosun.mspace.climate.adapter.out.LogNotifier;
import kr.ac.chosun.mspace.climate.adapter.out.SnapshotFile;
import kr.ac.chosun.mspace.climate.adapter.out.gemini.GeminiJudge;
import kr.ac.chosun.mspace.climate.adapter.out.gemini.JudgeProperties;
import kr.ac.chosun.mspace.climate.appliance.Appliance;
import kr.ac.chosun.mspace.climate.appliance.ApplianceKind;
import kr.ac.chosun.mspace.climate.appliance.ClimateFacade;
import kr.ac.chosun.mspace.climate.appliance.IrAircon;
import kr.ac.chosun.mspace.climate.appliance.TasmotaPlug;
import kr.ac.chosun.mspace.climate.appliance.VirtualAppliance;
import kr.ac.chosun.mspace.climate.application.AlertLog;
import kr.ac.chosun.mspace.climate.application.ClimateAgent;
import kr.ac.chosun.mspace.climate.application.ClimateProperties;
import kr.ac.chosun.mspace.climate.application.ClimateStore;
import kr.ac.chosun.mspace.climate.application.ClimateTools;
import kr.ac.chosun.mspace.climate.application.DecisionBook;
import kr.ac.chosun.mspace.climate.application.Notifier;
import kr.ac.chosun.mspace.climate.application.BoardModel;
import kr.ac.chosun.mspace.climate.application.LabReplay;
import kr.ac.chosun.mspace.climate.application.MqttProperties;
import kr.ac.chosun.mspace.climate.application.ReadingIntake;
import kr.ac.chosun.mspace.climate.application.RoomAnalyzer;
import kr.ac.chosun.mspace.climate.application.RoomSimulator;
import kr.ac.chosun.mspace.climate.application.SensorRegistry;
import kr.ac.chosun.mspace.climate.domain.AnomalyDetector;
import kr.ac.chosun.mspace.climate.domain.SoonRule;
import kr.ac.chosun.mspace.climate.domain.BaselineCalculator;
import kr.ac.chosun.mspace.climate.domain.Forecaster;
import kr.ac.chosun.mspace.climate.domain.TrendForecaster;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** 부품 조립. 기기 목록은 설정(climate.appliances)에서 어댑터를 골라 만든다 */
@Configuration
class ClimateConfig {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.system(SEOUL);
    }

    @Bean
    HttpClient applianceHttp() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Bean
    ClimateStore climateStore(ClimateProperties p, Clock clock) {
        return new ClimateStore(p, clock);
    }

    /**
     * 예측: 실습 시계열 모델(GRU)이 먼저, 못 하면(습도·값 부족·모델 없음) 최근 30분 직선(재웅 11/13).
     * climate.model.enabled=false면 직선만. anchor-minutes: 예측선을 최근 몇 분 평균에서 출발시킬지(1분 튐 누르기),
     * trend-weight: GRU 예측선에 최근 30분 직선을 얼마나 섞을지 (README 예측 모델 비교 7·16판)
     */
    @Bean
    Forecaster forecaster(ClimateProperties p,
                          @org.springframework.beans.factory.annotation.Value("${climate.model.enabled:true}") boolean model,
                          @org.springframework.beans.factory.annotation.Value("${climate.model.anchor-minutes:3}") int anchor,
                          @org.springframework.beans.factory.annotation.Value("${climate.model.trend-weight:0.25}") double weight) {
        Forecaster trend = new TrendForecaster(p.trendWindow(), p.minTrendPoints());
        if (!model) {
            return trend;
        }
        Forecaster gru = kr.ac.chosun.mspace.climate.adapter.out.model.GruForecaster.load(getClass().getClassLoader(), trend, SEOUL,
                anchor);
        if (gru == null) {
            return trend;
        }
        return weight > 0 ? new kr.ac.chosun.mspace.climate.domain.BlendForecaster(gru, trend, weight) : gru;
    }

    /**
     * "곧 넘음" 보조 규칙(CO2처럼 위 경계가 고정인 지표만). README "예측 모델 비교" 31판: 경계 20ppm 밑에 3분 머물면 미리 알림,
     * 1분 5ppm 넘게 급상승 중이면 7분 안일 때만. 0이면 끔
     */
    @Bean
    SoonRule soonRule(@org.springframework.beans.factory.annotation.Value("${climate.soon.near-band:0}") double nearBand,
                      @org.springframework.beans.factory.annotation.Value("${climate.soon.near-minutes:0}") int nearMinutes,
                      @org.springframework.beans.factory.annotation.Value("${climate.soon.steep-slope:0}") double steepSlope,
                      @org.springframework.beans.factory.annotation.Value("${climate.soon.steep-eta:0}") int steepEta) {
        return new SoonRule(nearBand, nearMinutes, steepSlope, steepEta);
    }

    @Bean
    RoomAnalyzer roomAnalyzer(ClimateProperties p, Forecaster forecaster, SoonRule soon, Clock clock) {
        return new RoomAnalyzer(p, new BaselineCalculator(SEOUL, p.k(), p.minSamples()), forecaster,
                new AnomalyDetector(p.lead(), p.stuck(), soon), clock);
    }

    @Bean
    ClimateFacade climateFacade(ClimateProperties p, HttpClient http, Clock clock) {
        return new ClimateFacade(appliances(p, http), p.holdManual(), 500, clock);
    }

    /**
     * 방 사용자 알림. CLIMATE_SERVICE_TOKEN이 있으면 core에 부탁하고(core가 그 방 사람에게 보냄),
     * 비면 지금처럼 관리자 화면에만 보인다
     */
    @Bean
    @ConditionalOnMissingBean
    Notifier notifier(HttpClient http,
                      @org.springframework.beans.factory.annotation.Value("${climate.notify.core-url:http://core:8080}") String coreUrl,
                      @org.springframework.beans.factory.annotation.Value("${climate.notify.token:}") String token) {
        return token == null || token.isBlank() ? new LogNotifier() : new CoreAirAlertNotifier(coreUrl, token, http);
    }

    @Bean
    AlertLog alertLog(ClimateProperties p, Notifier notifier, Clock clock) {
        return new AlertLog(p.alertEvery(), 500, notifier, clock);
    }

    @Bean
    DecisionBook decisionBook() {
        return new DecisionBook(200);
    }

    @Bean
    ClimateAgent climateAgent(ClimateStore store, RoomAnalyzer analyzer, ClimateFacade facade, AlertLog alerts,
                              ClimateProperties p, Clock clock, DecisionBook decisions, Notifier notifier) {
        return new ClimateAgent(store, analyzer, facade, alerts, p, clock, decisions, notifier.reachesStudents());
    }

    @Bean
    CoreRoomStatus coreRoomStatus(@org.springframework.beans.factory.annotation.Value("${climate.core-uri:http://core:8080}") String core,
                                  Clock clock, ClimateProperties p,
                                  @org.springframework.beans.factory.annotation.Value("${climate.sim.enabled:false}") boolean sim,
                                  @org.springframework.beans.factory.annotation.Value("${climate.sim.real-rooms:}") List<Integer> real) {
        // 시뮬레이션 중이면 실제 방(real-rooms) 말고는 core 재실을 쓰지 않는다(가상 방 손님은 시뮬레이션이 만듦)
        java.util.Set<Integer> skip = sim ? virtualRooms(p, real) : java.util.Set.of();
        return new CoreRoomStatus(core, clock, skip);
    }

    /** 시뮬레이션이 손님을 만드는 방 = 설정한 방 중 real-rooms에 없는 방 */
    static java.util.Set<Integer> virtualRooms(ClimateProperties p, List<Integer> real) {
        java.util.Set<Integer> out = new java.util.TreeSet<>(p.rooms().keySet());
        if (real != null) {
            out.removeAll(real);
        }
        return out;
    }

    @Bean
    ReadingIntake readingIntake(ClimateStore store, ClimateProperties p, ClimateAgent agent, LiveFeed live, Clock clock) {
        return new ReadingIntake(store, p.derive(), agent, (r, source) -> {
            if ("CO2".equals(r.kind())) {
                live.publish("reading", LiveReading.of(r, source));
            }
        }, clock);
    }

    /** 실습실 센서가 멈췄을 때 실측 녹화 재생. climate.replay.enabled=true일 때만 (화면에는 REPLAY로 밝힘) */
    @Bean
    @ConditionalOnProperty(name = "climate.replay.enabled", havingValue = "true")
    ReplayFeeder replayFeeder(ReadingIntake intake, MqttProperties m, Clock clock,
                              @org.springframework.beans.factory.annotation.Value("${climate.replay.resource:replay/lab-1min.csv.gz}") String resource,
                              @org.springframework.beans.factory.annotation.Value("${climate.replay.backfill-minutes:120}") int backfill)
            throws java.io.IOException {
        try (var in = new org.springframework.core.io.ClassPathResource(resource).getInputStream()) {
            return new ReplayFeeder(LabReplay.load(in), intake, m.spots(), backfill, clock);
        }
    }

    /** 방 공기 시뮬레이션 (FR-DEV-107). climate.sim.enabled=true일 때만 (화면에는 SIM으로 밝힘) */
    @Bean
    @ConditionalOnProperty(name = "climate.sim.enabled", havingValue = "true")
    SimFeeder simFeeder(ReadingIntake intake, ClimateStore store, ClimateFacade facade, ClimateProperties p, Clock clock,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.backfill-minutes:180}") int backfill,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.event-every-minutes:25}") double eventEvery,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.judge-every-seconds:10}") int judgeEvery,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.real-rooms:}") List<Integer> real,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.big-rooms:5}") List<Integer> big,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.people-small:3,5}") List<Integer> small,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.people-big:5,8}") List<Integer> bigPeople,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.gap-minutes:10,40}") List<Integer> gap,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.stay-minutes:50,120}") List<Integer> stay,
                        @org.springframework.beans.factory.annotation.Value("${climate.sim.open-hours:9,22}") List<Integer> open) {
        // 실제 방에 사람이 있을 때 가정하는 인원(core가 인원을 안 알려 줌): 작은 방은 최소~최대 가운데, 큰 방도 같게
        java.util.Map<Integer, Integer> people = new java.util.LinkedHashMap<>();
        java.util.Map<Integer, int[]> range = new java.util.LinkedHashMap<>();
        java.util.Set<Integer> virtual = virtualRooms(p, real);
        p.rooms().keySet().stream().sorted().forEach(id -> {
            List<Integer> r = big.contains(id) ? bigPeople : small;
            people.put(id, (r.get(0) + r.get(1) + 1) / 2);
            if (virtual.contains(id)) {
                range.put(id, new int[] {r.get(0), r.get(1)});
            }
        });
        RoomSimulator sim = new RoomSimulator(people, eventEvery, SEOUL, System.nanoTime(),
                new RoomSimulator.Visitors(range, gap.get(0), gap.get(1), stay.get(0), stay.get(1), open.get(0), open.get(1)));
        return new SimFeeder(sim, intake, store, facade, List.copyOf(people.keySet()), backfill, judgeEvery, clock);
    }

    /**
     * 시뮬레이션 값을 core에도 보낸다 (POST /api/sensor-events, 지영 11/13). 장치 토큰은 core와 같은 MSPACE_DEVICES에서
     * 방마다 sensor-N을 고른다. 토큰이 없는 방은 안 보낸다. 끄려면 CLIMATE_CORE_FEED_ENABLED=false
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = {"climate.sim.enabled", "climate.core-feed.enabled"}, havingValue = "true")
    kr.ac.chosun.mspace.climate.adapter.out.CoreSensorFeed coreSensorFeed(SimFeeder feeder, HttpClient http,
            @org.springframework.beans.factory.annotation.Value("${climate.core-feed.url:http://core:8080}") String url,
            @org.springframework.beans.factory.annotation.Value("${climate.core-feed.devices:}") String devices,
            @org.springframework.beans.factory.annotation.Value("${climate.core-feed.occupancy-every:20s}") Duration every) {
        var feed = new kr.ac.chosun.mspace.climate.adapter.out.CoreSensorFeed(url,
                kr.ac.chosun.mspace.climate.adapter.out.CoreSensorFeed.parse(devices), every, http);
        if (feed.rooms().isEmpty()) {
            org.slf4j.LoggerFactory.getLogger(ClimateConfig.class).info("core로 시뮬레이션 센서 값 안 보냄: sensor 장치 토큰 없음");
        } else {
            feeder.setOutbound(feed);
        }
        return feed;
    }

    /**
     * 가상 학생 (재웅 11/14): 가상 방(2~5번)에 가상 학생들이 실제 core 예약·QR 입실·퇴실을 한다. 학생 앱이 실시간으로 움직이고
     * 재실·공기 값이 예약과 맞는다. 가상 학생 목록(CLIMATE_SIM_STUDENTS="회원id:학번,…", infra "가상 학생 준비" 버튼이 넣음)이
     * 비면 꺼지고 지금처럼 시뮬레이션이 손님을 만든다. QR 장치 토큰이 없는 방은 빼고 지금처럼 둔다
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "climate.sim.enabled", havingValue = "true")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${climate.students.members:}' != ''")
    kr.ac.chosun.mspace.climate.adapter.in.scheduler.StudentSimRunner studentSimRunner(SimFeeder feeder, HttpClient http, Clock clock,
            ClimateProperties p,
            @org.springframework.beans.factory.annotation.Value("${climate.students.members:}") String members,
            @org.springframework.beans.factory.annotation.Value("${climate.core-feed.url:http://core:8080}") String url,
            @org.springframework.beans.factory.annotation.Value("${climate.core-feed.devices:}") String devices,
            @org.springframework.beans.factory.annotation.Value("${mspace.jwt.secret:}") String secret,
            @org.springframework.beans.factory.annotation.Value("${mspace.jwt.issuer:mspace-core}") String issuer,
            @org.springframework.beans.factory.annotation.Value("${climate.sim.real-rooms:}") List<Integer> real,
            @org.springframework.beans.factory.annotation.Value("${climate.sim.big-rooms:5}") List<Integer> big,
            @org.springframework.beans.factory.annotation.Value("${climate.sim.people-small:3,5}") List<Integer> small,
            @org.springframework.beans.factory.annotation.Value("${climate.sim.people-big:5,8}") List<Integer> bigPeople,
            @org.springframework.beans.factory.annotation.Value("${climate.sim.open-hours:9,22}") List<Integer> open,
            @org.springframework.beans.factory.annotation.Value("${climate.students.gap-minutes:10,50}") List<Integer> gap,
            @org.springframework.beans.factory.annotation.Value("${climate.students.every-seconds:10}") long every) {
        var list = kr.ac.chosun.mspace.climate.adapter.out.CoreStudentDesk.parseStudents(members);
        var qr = kr.ac.chosun.mspace.climate.adapter.out.CoreStudentDesk.parseQr(devices);
        java.util.Set<Long> ids = new java.util.HashSet<>();
        list.forEach(st -> ids.add(st.memberId()));
        var desk = new kr.ac.chosun.mspace.climate.adapter.out.CoreStudentDesk(url, secret, issuer, ids, qr, http, clock);
        java.util.Map<Integer, int[]> people = new java.util.LinkedHashMap<>();
        for (int id : virtualRooms(p, real)) {
            if (qr.containsKey(id)) {
                List<Integer> r = big.contains(id) ? bigPeople : small;
                people.put(id, new int[] {r.get(0), r.get(1)});
            }
        }
        RoomSimulator sim = feeder.simulator();
        sim.useExternalGuests(people.keySet());
        var d = kr.ac.chosun.mspace.climate.application.StudentSimulator.Settings.defaults();
        var settings = new kr.ac.chosun.mspace.climate.application.StudentSimulator.Settings(d.horizon(), gap.get(0), gap.get(1),
                open.get(0), open.get(1), d.instantRate(), d.dayAheadRate(), d.cancelRate(), d.noShowRate(),
                d.earlyLeaveRate(), d.autoCheckoutRate(), d.extendRate());
        var students = new kr.ac.chosun.mspace.climate.application.StudentSimulator(desk,
                new kr.ac.chosun.mspace.climate.application.StudentSimulator.Rooms() {
                    @Override
                    public void enter(int roomId, int n, java.time.Instant until) {
                        sim.enter(roomId, n, until);
                    }

                    @Override
                    public void leave(int roomId) {
                        sim.leave(roomId);
                    }
                }, list, people, settings, SEOUL, System.nanoTime());
        org.slf4j.LoggerFactory.getLogger(ClimateConfig.class).info("가상 학생 켬: {}명, 방 {}", list.size(), people.keySet());
        return new kr.ac.chosun.mspace.climate.adapter.in.scheduler.StudentSimRunner(students, clock, every);
    }

    @Bean
    SensorRegistry sensorRegistry(MqttProperties m) {
        return new SensorRegistry(m.autoRooms() == null ? List.of() : m.autoRooms(), m.spots());
    }

    @Bean
    BoardModel boardModel() {
        return new BoardModel();
    }

    /** 교육장 브로커 직접 구독. climate.mqtt.enabled=true일 때만 (테스트·로컬은 끔) */
    @Bean
    @ConditionalOnProperty(name = "climate.mqtt.enabled", havingValue = "true")
    MqttSensorClient mqttSensorClient(MqttProperties m, ReadingIntake intake, SensorRegistry sensors, BoardModel model,
                                      Clock clock) {
        return new MqttSensorClient(m, intake, sensors, model, clock);
    }

    /** 오디 공기 도구 (MCP로 열림: room_status·set_aircon·set_ventilator·set_purifier). 안전 규칙은 도구 안에 */
    @Bean
    ClimateTools climateTools(ClimateStore store, RoomAnalyzer analyzer, ClimateFacade facade, ClimateProperties p) {
        return new ClimateTools(store, analyzer, facade, p);
    }

    /**
     * 제미나이 판단 에이전트. 키가 있으면 켤 기기를 제미나이가 MCP 도구로 고르고, 없거나 실패하면 규칙이 한다.
     * 끄기(빈 방·평소로 돌아옴)는 언제나 규칙이 한다
     */
    @Bean(destroyMethod = "close")
    GeminiJudge geminiJudge(JudgeProperties jp, ClimateAgent agent, Clock clock) {
        GeminiJudge judge = new GeminiJudge(jp, JsonMapper.builder().build(), clock);
        agent.useJudge(judge);
        return judge;
    }

    @Bean
    SnapshotFile snapshotFile(ClimateProperties p) {
        return new SnapshotFile(p.dataDir());
    }

    /** 설정이 비면 방마다 가상 에어컨·공기청정기·환풍기 (FR-DEV-106 시연) */
    static List<Appliance> appliances(ClimateProperties p, HttpClient http) {
        List<Appliance> list = new ArrayList<>();
        if (p.appliances() == null || p.appliances().isEmpty()) {
            for (int room : p.rooms().keySet()) {
                list.add(new VirtualAppliance("ac-" + room, room, ApplianceKind.AIRCON));
                list.add(new VirtualAppliance("purifier-" + room, room, ApplianceKind.PURIFIER));
                list.add(new VirtualAppliance("fan-" + room, room, ApplianceKind.VENTILATOR));
            }
            return list;
        }
        for (ClimateProperties.ApplianceConfig c : p.appliances()) {
            if (!p.rooms().containsKey(c.room())) {
                throw new IllegalStateException("climate.appliances의 방 번호가 climate.rooms에 없어요: " + c.id());
            }
            String adapter = c.adapter() == null ? "virtual" : c.adapter().toLowerCase();
            list.add(switch (adapter) {
                case "virtual" -> new VirtualAppliance(c.id(), c.room(), c.kind());
                case "ir" -> new IrAircon(c.id(), c.room(), c.brand() == null ? "SAMSUNG" : c.brand(), c.url(), http);
                case "tasmota" -> new TasmotaPlug(c.id(), c.room(), c.kind(), c.brand() == null ? "플러그" : c.brand(),
                        c.url(), http);
                default -> throw new IllegalStateException("모르는 기기 어댑터: " + c.adapter() + " (" + c.id() + ")");
            });
        }
        return list;
    }
}
