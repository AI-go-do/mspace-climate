package kr.ac.chosun.mspace.climate.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.appliance.ApplianceCommand;
import kr.ac.chosun.mspace.climate.appliance.ApplianceKind;
import kr.ac.chosun.mspace.climate.appliance.VirtualAppliance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 오디 공기 도구의 안전망: 모델이 무엇을 불러도 모르는 방·자동 제어 끈 방·센서 끊긴 방·빈 방에서는 켜지 않고,
 * 목표 온도는 설정 범위(냉방 24~26, 난방 20~22) 밖이면 거절한다. 끄기는 언제나 된다.
 */
class ClimateToolsTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z");

    final MutableClock clock = new MutableClock(T0);
    final ClimateFixture f = new ClimateFixture(clock, List.of(
            new VirtualAppliance("ac-1", 1, ApplianceKind.AIRCON),
            new VirtualAppliance("fan-1", 1, ApplianceKind.VENTILATOR),
            new VirtualAppliance("pur-1", 1, ApplianceKind.PURIFIER),
            new VirtualAppliance("fan-2", 2, ApplianceKind.VENTILATOR)));
    final ClimateTools tools = new ClimateTools(f.store, f.analyzer, f.facade, f.props);

    /** 1번 방: 방금 값이 들어왔고 사람이 있다 */
    void occupiedRoom1() {
        f.intake.direct(ClimateFixture.co2("e1", 1, 820, 25.4, 48, T0));
        f.store.setOccupancy(1, true, T0);
    }

    kr.ac.chosun.mspace.climate.appliance.ApplianceState state(String id) {
        int room = Integer.parseInt(id.substring(id.indexOf('-') + 1));
        return f.facade.states(room).stream().filter(s -> s.applianceId().equals(id)).findFirst().orElseThrow();
    }

    ApplianceCommand.Power power(String id) {
        return state(id).power();
    }

    @Test
    @DisplayName("사람이 있는 방: 냉방 25°C는 켜고, 범위 끝 24·26도 받고, 23·27은 거절한다")
    void coolRange() {
        occupiedRoom1();

        assertThat(tools.aircon(1, "cool", 25, "더워요")).isEqualTo(new ClimateTools.Result(true, "에어컨 냉방 25°C"));
        assertThat(f.facade.recentActions(1).get(0).reason()).isEqualTo("더워요");
        assertThat(tools.aircon(1, "COOL", 24, null).ok()).isTrue();
        assertThat(tools.aircon(1, "COOL", 26, " ").ok()).isTrue();
        assertThat(tools.aircon(1, "COOL", 23, null)).isEqualTo(new ClimateTools.Result(false, "냉방 목표 온도는 24~26°C 안이어야 해요"));
        assertThat(tools.aircon(1, "COOL", 27, null).ok()).isFalse();
        assertThat(tools.aircon(1, "COOL", null, null).ok()).isFalse();
    }

    @Test
    @DisplayName("난방은 20~22°C만, 제습은 온도 없이, 모르는 모드는 거절")
    void heatDryUnknown() {
        occupiedRoom1();

        assertThat(tools.aircon(1, "HEAT", 21, null)).isEqualTo(new ClimateTools.Result(true, "에어컨 난방 21°C"));
        assertThat(state("ac-1").mode()).isEqualTo(ApplianceCommand.Mode.HEAT);
        assertThat(tools.aircon(1, "HEAT", 23, null)).isEqualTo(new ClimateTools.Result(false, "난방 목표 온도는 20~22°C 안이어야 해요"));
        assertThat(tools.aircon(1, "dry", null, null)).isEqualTo(new ClimateTools.Result(true, "에어컨 제습"));
        assertThat(tools.aircon(1, "FAN", null, null)).isEqualTo(new ClimateTools.Result(false, "mode는 COOL·HEAT·DRY·OFF 중 하나예요"));
        assertThat(tools.aircon(1, null, null, null).ok()).isFalse();
    }

    @Test
    @DisplayName("빈 방·재실 모름·자동 제어 끈 방·센서 끊긴 방에서는 켜지 않는다(끄기는 된다)")
    void refusals() {
        f.intake.direct(ClimateFixture.co2("e1", 1, 820, 25.4, 48, T0));
        assertThat(tools.aircon(1, "COOL", 25, null)).isEqualTo(new ClimateTools.Result(false, "사람이 있는지 몰라 켤 수 없어요"));

        f.store.setOccupancy(1, false, T0);
        assertThat(tools.power(1, ApplianceKind.VENTILATOR, true, null)).isEqualTo(new ClimateTools.Result(false, "빈 방이라 켤 수 없어요"));

        f.store.setOccupancy(1, true, T0);
        f.store.setAuto(1, false);
        assertThat(tools.aircon(1, "COOL", 25, null)).isEqualTo(new ClimateTools.Result(false, "자동 제어를 꺼 둔 방이라 켤 수 없어요"));
        f.store.setAuto(1, true);

        clock.advance(Duration.ofHours(1));   // 값이 1시간째 안 옴
        assertThat(tools.aircon(1, "COOL", 25, null)).isEqualTo(new ClimateTools.Result(false, "센서 값이 끊긴 방이라 켤 수 없어요"));
        assertThat(power("ac-1")).isNotEqualTo(ApplianceCommand.Power.ON);

        // 끄기는 어떤 상태에서도 된다
        assertThat(tools.aircon(1, "off", null, null)).isEqualTo(new ClimateTools.Result(true, "에어컨 끔"));
        assertThat(tools.power(1, ApplianceKind.VENTILATOR, false, null)).isEqualTo(new ClimateTools.Result(true, "환풍기 끔"));
    }

    @Test
    @DisplayName("없는 기기는 없다고 하고, 없는 방은 예외로 막는다")
    void missing() {
        f.intake.direct(ClimateFixture.co2("e2", 2, 700, 24, 45, T0));
        f.store.setOccupancy(2, true, T0);

        assertThat(tools.aircon(2, "COOL", 25, null)).isEqualTo(new ClimateTools.Result(false, "이 방엔 에어컨이 없어요"));
        assertThat(tools.power(2, ApplianceKind.PURIFIER, true, null)).isEqualTo(new ClimateTools.Result(false, "이 방엔 공기청정기가 없어요"));
        assertThat(tools.power(2, ApplianceKind.VENTILATOR, true, "CO2 높음")).isEqualTo(new ClimateTools.Result(true, "환풍기 켬"));
        assertThatThrownBy(() -> tools.roomStatus(9)).isInstanceOf(IllegalArgumentException.class).hasMessage("없는 방: 9");
        assertThatThrownBy(() -> tools.aircon(9, "OFF", null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("공기청정기는 사람이 있으면 켜고 끈다")
    void purifier() {
        occupiedRoom1();
        assertThat(tools.power(1, ApplianceKind.PURIFIER, true, null)).isEqualTo(new ClimateTools.Result(true, "공기청정기 켬"));
        assertThat(power("pur-1")).isEqualTo(ApplianceCommand.Power.ON);
    }

    @Test
    @DisplayName("방 상태 한 장: 재실·지금 값(소수 한 자리)·기기·목표 범위를 모델에 줄 모양으로")
    @SuppressWarnings("unchecked")
    void roomStatus() {
        occupiedRoom1();
        tools.aircon(1, "COOL", 25, null);

        Map<String, Object> s = tools.roomStatus(1);

        assertThat(s).containsEntry("roomId", 1).containsEntry("roomName", "1번 방").containsEntry("occupied", "있음")
                .containsEntry("autoControl", true).containsEntry("sensorOffline", false)
                .containsEntry("coolTargetRangeC", List.of(24, 26)).containsEntry("heatTargetRangeC", List.of(20, 22));
        Map<String, Object> metrics = (Map<String, Object>) s.get("metrics");
        assertThat((Map<String, Object>) metrics.get("TEMPERATURE")).containsEntry("now", 25.4).containsEntry("unit", "°C");
        assertThat((Map<String, Object>) metrics.get("CO2")).containsEntry("now", 820.0);
        List<Map<String, Object>> devices = (List<Map<String, Object>>) s.get("devices");
        assertThat(devices).anySatisfy(d -> assertThat(d).containsEntry("kind", "AIRCON").containsEntry("power", "ON")
                .containsEntry("mode", "COOL").containsEntry("targetC", 25));
        assertThat(devices).anySatisfy(d -> assertThat(d).containsEntry("kind", "VENTILATOR").containsEntry("power", "OFF"));

        f.store.setOccupancy(1, false, T0);
        assertThat(tools.roomStatus(1)).containsEntry("occupied", "없음");
        assertThat(tools.roomStatus(2)).containsEntry("occupied", "모름");
    }
}
