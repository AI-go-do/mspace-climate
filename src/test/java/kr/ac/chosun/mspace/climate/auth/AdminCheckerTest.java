package kr.ac.chosun.mspace.climate.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import kr.ac.chosun.mspace.climate.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 관리자인지는 core가 정한다: 그 사람 토큰으로 core 관리자 API를 불러 200이면 관리자, 401·403이면 아님 */
class AdminCheckerTest {

    final MutableClock clock = new MutableClock(Instant.parse("2026-11-12T05:00:00Z"));
    final AtomicInteger asked = new AtomicInteger();
    volatile int status = 200;
    HttpServer core;

    AdminChecker checker() throws Exception {
        core = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        core.createContext("/api/admin/rooms/environment", ex -> {
            asked.incrementAndGet();
            int code = "Bearer admin".equals(ex.getRequestHeaders().getFirst("Authorization")) ? status : 403;
            ex.sendResponseHeaders(code, -1);
            ex.close();
        });
        core.start();
        return new AdminChecker("http://127.0.0.1:" + core.getAddress().getPort(), clock);
    }

    @AfterEach
    void stop() {
        if (core != null) {
            core.stop(0);
        }
    }

    @Test
    @DisplayName("core가 200이면 통과, 403이면 ADMIN_ONLY. 결과는 회원마다 5분 기억한다")
    void adminAndCache() throws Exception {
        AdminChecker c = checker();

        assertThatCode(() -> c.requireAdmin(1, "Bearer admin")).doesNotThrowAnyException();
        c.requireAdmin(1, "Bearer admin");
        assertThat(asked.get()).isEqualTo(1);

        assertThatThrownBy(() -> c.requireAdmin(2, "Bearer student"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("ADMIN_ONLY");
                });

        // 5분이 지나면 다시 묻는다(그사이 관리자에서 빠졌으면 막힌다)
        clock.advance(Duration.ofMinutes(6));
        status = 403;
        assertThatThrownBy(() -> c.requireAdmin(1, "Bearer admin")).isInstanceOf(ApiException.class);
        assertThat(asked.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("core가 500이거나 꺼져 있으면 관리자라고 보지 않고 503 CORE_UNAVAILABLE(기억하지 않음)")
    void coreDown() throws Exception {
        AdminChecker c = checker();
        status = 500;
        assertThatThrownBy(() -> c.requireAdmin(1, "Bearer admin"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("CORE_UNAVAILABLE"));
        status = 200;
        assertThatCode(() -> c.requireAdmin(1, "Bearer admin")).doesNotThrowAnyException();

        AdminChecker down = new AdminChecker("http://127.0.0.1:1", clock);
        assertThatThrownBy(() -> down.requireAdmin(1, "Bearer admin"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
