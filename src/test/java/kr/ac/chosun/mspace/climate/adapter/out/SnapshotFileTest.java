package kr.ac.chosun.mspace.climate.adapter.out;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.appliance.ApplianceCommand;
import kr.ac.chosun.mspace.climate.appliance.ApplianceKind;
import kr.ac.chosun.mspace.climate.appliance.VirtualAppliance;
import kr.ac.chosun.mspace.climate.application.Alert;
import kr.ac.chosun.mspace.climate.application.Decision;
import kr.ac.chosun.mspace.climate.domain.Finding;
import kr.ac.chosun.mspace.climate.domain.Metric;
import kr.ac.chosun.mspace.climate.domain.Sample;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 재시작해도 기록·기기 상태·조치·알림·판단이 이어지는지 (climate-state.json) */
class SnapshotFileTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z");

    @TempDir
    Path dir;

    ClimateFixture fixture() {
        return new ClimateFixture(new MutableClock(T0), List.of(new VirtualAppliance("ac-1", 1, ApplianceKind.AIRCON)));
    }

    @Test
    @DisplayName("저장한 파일로 새로 켠 climate가 같은 기록·자동 제어·기기 상태·조치·알림·판단을 되살린다")
    void roundTrip() {
        var before = fixture();
        before.intake.direct(ClimateFixture.co2("e1", 1, 700, 23.5, 44, T0.minus(Duration.ofMinutes(2))));
        before.intake.direct(ClimateFixture.co2("e2", 1, 760, 23.7, 45, T0.minus(Duration.ofMinutes(1))));
        before.store.setAuto(2, false);
        before.facade.cool(1, 24, "더움");
        before.alerts.raise(new Alert(T0, 1, Alert.Audience.ADMIN, Metric.CO2, Finding.Kind.OVER, "1번 방 CO2", null));
        var d = new Decision("d-1", 1, "1번 방", Metric.CO2, "air", Finding.Kind.OVER, T0, null,
                Map.of(Decision.Step.DETECT, new Decision.StepState(Decision.Status.DONE, "넘음", T0)));
        before.decisions.put(d);
        var file = new SnapshotFile(dir.toString());

        file.save(before.store, before.facade, before.alerts, before.decisions);
        var after = fixture();
        file.load(after.store, after.facade, after.alerts, after.decisions);

        assertThat(after.store.view(1).history().get(Metric.CO2)).extracting(Sample::value).containsExactly(700.0, 760.0);
        assertThat(after.store.view(1).history().get(Metric.TEMPERATURE)).extracting(Sample::value)
                .containsExactly(23.5, 23.7);
        assertThat(after.store.view(2).auto()).isFalse();
        assertThat(after.store.view(1).auto()).isTrue();
        assertThat(after.facade.states(1).get(0).power()).isEqualTo(ApplianceCommand.Power.ON);
        assertThat(after.facade.recentActions(10)).hasSize(1);
        assertThat(after.alerts.recent(10)).extracting(Alert::message).containsExactly("1번 방 CO2");
        assertThat(after.decisions.byId("d-1")).isNotNull();
        assertThat(after.decisions.openIn(1)).extracting(Decision::id).containsExactly("d-1");
        assertThat(dir.resolve("climate-state.json.tmp")).doesNotExist();
    }

    @Test
    @DisplayName("파일이 깨져 있으면 빈 기록으로 켜진다(예외로 서비스가 안 뜨는 일 없음)")
    void brokenFileStartsEmpty() throws Exception {
        Files.writeString(dir.resolve("climate-state.json"), "{\"rooms\":[{\"roomId\":1, 끊김");
        var after = fixture();

        new SnapshotFile(dir.toString()).load(after.store, after.facade, after.alerts, after.decisions);

        assertThat(after.store.view(1).history().get(Metric.CO2)).isEmpty();
        assertThat(after.alerts.recent(10)).isEmpty();
    }

    @Test
    @DisplayName("data-dir이 비어 있으면 파일을 쓰지도 읽지도 않는다(테스트·로컬)")
    void disabledWhenNoDir() throws Exception {
        var f = fixture();
        f.intake.direct(ClimateFixture.co2("e1", 1, 700, 23.5, 44, T0));
        var off = new SnapshotFile(" ");

        off.save(f.store, f.facade, f.alerts, f.decisions);
        off.load(f.store, f.facade, f.alerts, f.decisions);

        try (var files = Files.list(dir)) {
            assertThat(files).isEmpty();
        }
        assertThat(f.store.view(1).history().get(Metric.CO2)).hasSize(1);
    }

    @Test
    @DisplayName("파일이 아직 없으면(첫 실행) 아무것도 바꾸지 않는다")
    void firstRun() {
        var f = fixture();
        f.store.setAuto(1, false);

        new SnapshotFile(dir.resolve("new").toString()).load(f.store, f.facade, f.alerts, f.decisions);

        assertThat(f.store.view(1).auto()).isFalse();
    }
}
