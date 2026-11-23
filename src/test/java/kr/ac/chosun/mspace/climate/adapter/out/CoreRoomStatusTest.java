package kr.ac.chosun.mspace.climate.adapter.out;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import kr.ac.chosun.mspace.climate.application.ClimateProperties;
import kr.ac.chosun.mspace.climate.application.ClimateStore;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.MetricRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** core 방 현황 → 재실. 가상 방은 건너뛴다 */
class CoreRoomStatusTest {

    @Test
    @DisplayName("가상 방(시뮬레이션 손님)은 core 재실을 받지 않고, 실제 방(1번)만 core 재실을 따른다")
    void skipsVirtualRooms() {
        // given
        Clock clock = Clock.fixed(Instant.parse("2026-11-12T06:00:00Z"), ZoneOffset.UTC);
        ClimateStore store = new ClimateStore(props(), clock);
        CoreRoomStatus status = new CoreRoomStatus("http://core", clock, Set.of(2));
        var body = JsonMapper.builder().build().readTree("""
                {"rooms":[{"roomId":1,"presence":"UNKNOWN","status":"IN_USE"},
                          {"roomId":2,"presence":"EMPTY","status":"AVAILABLE"}]}""");
        // when
        status.apply(body, store);
        // then
        assertThat(store.view(1).occupied()).isTrue();
        assertThat(store.view(2).occupied()).isNull();
    }

    @Test
    @DisplayName("core 방 현황을 HTTP로 읽어 OCCUPIED는 있음, EMPTY는 없음, 센서 없고 예약도 없으면 모름(null)으로 넣는다")
    void pullFromCore() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-11-12T06:00:00Z"), ZoneOffset.UTC);
        ClimateStore store = new ClimateStore(props3(), clock);
        var body = new java.util.concurrent.atomic.AtomicReference<>("""
                {"rooms":[{"roomId":1,"presence":"OCCUPIED","status":"AVAILABLE"},
                          {"roomId":2,"presence":"EMPTY","status":"IN_USE"},
                          {"roomId":3,"presence":"UNKNOWN","status":"RESERVED"}]}""");
        var code = new java.util.concurrent.atomic.AtomicInteger(200);
        var paths = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var core = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        core.createContext("/", ex -> {
            paths.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            byte[] out = body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code.get(), out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        core.start();
        try {
            CoreRoomStatus status = new CoreRoomStatus("http://127.0.0.1:" + core.getAddress().getPort(), clock);

            status.pull(store);

            assertThat(paths).containsExactly("GET /api/rooms/status");
            assertThat(store.view(1).occupied()).isTrue();
            assertThat(store.view(2).occupied()).isFalse();   // 센서가 비었다고 하면 예약보다 센서를 믿는다
            assertThat(store.view(3).occupied()).isNull();

            // core가 500을 내면 지난 값을 그대로 둔다
            code.set(500);
            body.set("{\"rooms\":[{\"roomId\":1,\"presence\":\"EMPTY\"}]}");
            status.pull(store);
            assertThat(store.view(1).occupied()).isTrue();

            // 응답이 JSON이 아니어도 예외 없이 지난 값을 둔다
            code.set(200);
            body.set("<html>점검 중</html>");
            status.pull(store);
            assertThat(store.view(1).occupied()).isTrue();
        } finally {
            core.stop(0);
        }

        // core가 꺼져 있어도 예외 없이 지나간다
        new CoreRoomStatus("http://127.0.0.1:1", clock).pull(store);
        assertThat(store.view(1).occupied()).isTrue();
    }

    static ClimateProperties props3() {
        return new ClimateProperties(Map.of(1, "1번 방", 2, "2번 방", 3, "3번 방"), Duration.ofDays(7), 2.5, 30,
                Duration.ofMinutes(30), 5, Duration.ofMinutes(15), Duration.ofMinutes(20), Duration.ofMinutes(10),
                Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ofMinutes(30),
                Map.of(Metric.CO2, new MetricRule(null, 1000.0, 150, 400, false, null)),
                new ClimateProperties.Comfort(24, 26, 20, 22), List.of(), null, null, null);
    }

    /** 방 1·2만 있는 설정 */
    static ClimateProperties props() {
        return new ClimateProperties(Map.of(1, "1번 방", 2, "2번 방"), Duration.ofDays(7), 2.5, 30,
                Duration.ofMinutes(30), 5, Duration.ofMinutes(15), Duration.ofMinutes(20), Duration.ofMinutes(10),
                Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ofMinutes(30),
                Map.of(Metric.CO2, new MetricRule(null, 1000.0, 150, 400, false, null)),
                new ClimateProperties.Comfort(24, 26, 20, 22), List.of(), null, null, null);
    }
}
