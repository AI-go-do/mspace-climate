package kr.ac.chosun.mspace.climate.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import kr.ac.chosun.mspace.climate.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** climate도 core와 같은 기준(HS256 서명·exp·iss)으로 토큰을 한 번 더 본다 */
class JwtVerifierTest {

    static final String SECRET = "test-secret-test-secret-test-secret-0123456789";
    static final Instant NOW = Instant.parse("2026-11-12T05:00:00Z");

    final MutableClock clock = new MutableClock(NOW);
    final JwtVerifier verifier = new JwtVerifier(SECRET, "mspace-core", clock);

    static String token(JWSAlgorithm alg, String secret, String iss, Instant exp, String sub) throws Exception {
        var b = new JWTClaimsSet.Builder().issuer(iss).subject(sub);
        if (exp != null) {
            b.expirationTime(Date.from(exp));
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(alg), b.build());
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return "Bearer " + jwt.serialize();
    }

    static String ok(Instant exp) throws Exception {
        return token(JWSAlgorithm.HS256, SECRET, "mspace-core", exp, "42");
    }

    void rejects(String auth) {
        assertThatThrownBy(() -> verifier.memberId(auth))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("로그인이 필요해요"));
    }

    @Test
    @DisplayName("맞는 토큰이면 subject를 회원 번호로 돌려준다")
    void valid() throws Exception {
        assertThat(verifier.memberId(ok(NOW.plusSeconds(60)))).isEqualTo(42L);
    }

    @Test
    @DisplayName("만료(지금과 같은 시각 포함)·exp 없음·다른 발급자·다른 비밀값·HS512·subject가 숫자 아님은 401")
    void invalid() throws Exception {
        rejects(ok(NOW));
        rejects(ok(NOW.minusSeconds(1)));
        rejects(token(JWSAlgorithm.HS256, SECRET, "mspace-core", null, "42"));
        rejects(token(JWSAlgorithm.HS256, SECRET, "someone", NOW.plusSeconds(60), "42"));
        rejects(token(JWSAlgorithm.HS256, "other-secret-other-secret-other-secret-01", "mspace-core", NOW.plusSeconds(60), "42"));
        rejects(token(JWSAlgorithm.HS512, SECRET + SECRET, "mspace-core", NOW.plusSeconds(60), "42"));
        rejects(token(JWSAlgorithm.HS256, SECRET, "mspace-core", NOW.plusSeconds(60), "kim"));
    }

    @Test
    @DisplayName("헤더가 없거나 Bearer가 아니거나 비었거나 JWT 모양이 아니면 401")
    void badHeader() {
        rejects(null);
        rejects("Basic dXNlcjpwYXNz");
        rejects("Bearer ");
        rejects("Bearer not-a-jwt");
    }

    @Test
    @DisplayName("JWT_SECRET이 없거나 32바이트(UTF-8) 미만이면 켜지지 않는다")
    void secret() {
        assertThatThrownBy(() -> new JwtVerifier("", "mspace-core", clock)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtVerifier(null, "mspace-core", clock)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtVerifier("a".repeat(31), "mspace-core", clock)).isInstanceOf(IllegalStateException.class);
        assertThat(new JwtVerifier("가".repeat(11), "mspace-core", clock)).isNotNull();
    }
}
