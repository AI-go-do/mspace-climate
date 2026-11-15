package kr.ac.chosun.mspace.climate.domain;

/**
 * "곧 넘음"을 예측선 말고도 더 보는 규칙. 위 경계가 고정(fixedUpper, CO2 1000ppm)인 지표에만 쓴다.
 * 실측 채점(README "예측 모델 비교" 18~32판, 8주로 고르고 19일로 확인)에서 남은 실수 두 가지를 겨냥했다.
 * <ul>
 *   <li>near: 경계 바로 밑(경계 − nearBand)에 최근 3분 평균이 nearMinutes분 이어지고 내려가는 중이 아니면 "곧 넘음".
 *       950~990에 오래 머물다 1000을 살짝 넘는 늦음을 미리 잡는다</li>
 *   <li>steep: 1분에 steepSlope 넘게 가파르게 오르는 중이면 steepEta분 안에 닿을 때만 "곧 넘음".
 *       수업 시작 급상승을 예측선이 너무 높게 끌어올린 헛알림을 거른다</li>
 * </ul>
 * 0이면 그 규칙은 끈다.
 */
public record SoonRule(double nearBand, int nearMinutes, double steepSlope, int steepEta) {

    public static final SoonRule NONE = new SoonRule(0, 0, 0, 0);

    public boolean near() {
        return nearBand > 0 && nearMinutes > 0;
    }

    public boolean steep() {
        return steepSlope > 0 && steepEta > 0;
    }
}
