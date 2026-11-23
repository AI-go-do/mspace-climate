package kr.ac.chosun.mspace.climate.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kr.ac.chosun.mspace.climate.ClimateFixture;
import kr.ac.chosun.mspace.climate.MutableClock;
import kr.ac.chosun.mspace.climate.adapter.in.scheduler.SimFeeder;
import kr.ac.chosun.mspace.climate.adapter.in.scheduler.StudentSimRunner;
import kr.ac.chosun.mspace.climate.application.RoomSimulator;
import kr.ac.chosun.mspace.climate.application.StudentSimulator;
import kr.ac.chosun.mspace.climate.auth.AdminChecker;
import kr.ac.chosun.mspace.climate.auth.ApiException;
import kr.ac.chosun.mspace.climate.auth.JwtVerifier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.HttpStatus;

/** 시연용 상황 일으키기·가상 학생: 관리자만, 꺼져 있으면 404, 잘못된 kind는 400, 비어 있는 학생 방은 가상 학생이 먼저 들어온다 */
class SimControllerTest {

    static final Instant T0 = Instant.parse("2026-11-12T05:00:00Z");
    static final String ADMIN = "Bearer admin";

    final MutableClock clock = new MutableClock(T0);
    final List<String> published = new ArrayList<>();

    /** 토큰 글자로 회원을 정하는 확인기(서명 검사는 JwtVerifierTest가 본다) */
    final JwtVerifier jwt = new JwtVerifier("test-secret-test-secret-test-secret-0123456789", "mspace-core", clock) {
        @Override
        public long memberId(String authorization) {
            if (authorization == null) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요해요");
            }
            return ADMIN.equals(authorization) ? 1 : 2;
        }
    };

    /** 회원 1만 관리자(관리자 확인 자체는 AdminCheckerTest가 본다) */
    final AdminChecker admins = new AdminChecker("http://unused", clock) {
        @Override
        public void requireAdmin(long memberId, String authorization) {
            if (memberId != 1) {
                throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_ONLY", "관리자만 할 수 있어요");
            }
        }
    };

    final LiveFeed live = new LiveFeed() {
        @Override
        public void publish(String name, Object data) {
            published.add(name + data);
        }
    };

    /** core 없이 걸음만 기록하는 가상 학생 */
    static class Students extends StudentSimulator {
        final List<Integer> walked = new ArrayList<>();
        boolean allow = true;

        Students() {
            super(null, null, List.of(), Map.of(2, new int[] {3, 4}), StudentSimulator.Settings.defaults(),
                    ZoneId.of("Asia/Seoul"), 1);
        }

        @Override
        public synchronized boolean walkIn(int roomId, Instant now) {
            walked.add(roomId);
            return allow;
        }

        @Override
        public synchronized List<VisitView> plan() {
            return List.of();
        }
    }

    SimController controller(SimFeeder feeder, StudentSimRunner runner) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        if (feeder != null) {
            beans.registerSingleton("feeder", feeder);
        }
        if (runner != null) {
            beans.registerSingleton("runner", runner);
        }
        return new SimController(beans.getBeanProvider(SimFeeder.class), beans.getBeanProvider(StudentSimRunner.class),
                jwt, admins, live, clock);
    }

    SimFeeder feeder() {
        var f = new ClimateFixture(clock);
        var sim = new RoomSimulator(Map.of(1, 4, 2, 4), 1_000_000, ZoneId.of("Asia/Seoul"), 1,
                new RoomSimulator.Visitors(Map.of(2, new int[] {3, 4}), 0, 10, 30, 60));
        var feeder = new SimFeeder(sim, f.intake, f.store, f.facade, List.of(1, 2), 0, 60, clock);
        sim.useExternalGuests(java.util.Set.of(2));   // 2번 방 손님은 가상 학생이 정함(지금 비어 있음)
        feeder.backfill();
        return feeder;
    }

    static int status(Runnable r) {
        try {
            r.run();
            return 200;
        } catch (ApiException e) {
            return e.status().value();
        }
    }

    @Test
    @DisplayName("관리자가 HEAT를 일으키면 그 방에 상황이 생기고 화면에 tick을 알린다. 비어 있는 가상 학생 방이면 학생이 먼저 들어온다")
    void triggerHeat() {
        var students = new Students();
        try (var runner = new StudentSimRunner(students, clock, 10)) {
            var c = controller(feeder(), runner);

            Map<String, Object> res = c.event(ADMIN, 2, Map.of("kind", "HEAT"));

            assertThat(res).containsEntry("roomId", 2).containsEntry("kind", "HEAT").containsEntry("minutes", 20)
                    .containsEntry("walkIn", true);
            assertThat(students.walked).containsExactly(2);
            assertThat(published).containsExactly("tick{roomId=2}");

            // 가상 학생이 없는 방(1번)은 상황만 일으킨다
            assertThat(c.event(ADMIN, 1, Map.of("kind", "STUFFY"))).containsEntry("walkIn", false);
            assertThat(students.walked).containsExactly(2);
        }
    }

    @Test
    @DisplayName("학생이면 403, 로그인 없으면 401, kind가 틀리면 400, 없는 방은 404, 시뮬레이션이 꺼져 있으면 404 SIM_OFF")
    void guards() {
        var c = controller(feeder(), null);
        assertThat(status(() -> c.event("Bearer student", 1, Map.of("kind", "HEAT")))).isEqualTo(403);
        assertThat(status(() -> c.event(null, 1, Map.of("kind", "HEAT")))).isEqualTo(401);
        assertThat(status(() -> c.event(ADMIN, 1, Map.of("kind", "COLD")))).isEqualTo(400);
        assertThat(status(() -> c.event(ADMIN, 1, null))).isEqualTo(400);
        assertThat(status(() -> c.event(ADMIN, 9, Map.of("kind", "HEAT")))).isEqualTo(404);
        assertThatThrownBy(() -> controller(null, null).event(ADMIN, 1, Map.of("kind", "HEAT")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SIM_OFF"));
        assertThat(published).isEmpty();
    }

    @Test
    @DisplayName("가상 학생 바로 들어오기: 학생 방이 아니면 404, 바쁘면 409 ROOM_BUSY. 계획 보기는 꺼져 있으면 404")
    void walkInAndPlan() {
        var students = new Students();
        try (var runner = new StudentSimRunner(students, clock, 10)) {
            var c = controller(null, runner);
            assertThat(c.walkIn(ADMIN, 2)).containsEntry("walkIn", true);
            assertThat(status(() -> c.walkIn(ADMIN, 1))).isEqualTo(404);
            students.allow = false;
            assertThatThrownBy(() -> c.walkIn(ADMIN, 2)).isInstanceOfSatisfying(ApiException.class,
                    e -> assertThat(e.code()).isEqualTo("ROOM_BUSY"));
            assertThat(c.students(ADMIN)).isEmpty();
            assertThat(status(() -> c.students("Bearer student"))).isEqualTo(403);
        }
        assertThat(status(() -> controller(null, null).students(ADMIN))).isEqualTo(404);
        assertThat(status(() -> controller(null, null).walkIn(ADMIN, 2))).isEqualTo(404);
    }
}
