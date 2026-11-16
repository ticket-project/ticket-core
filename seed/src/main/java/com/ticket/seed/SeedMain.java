package com.ticket.seed;

import java.util.Map;

/**
 * DB에 초기 데이터를 적재하고 종료하는 독립 실행 프로그램이다. 첫 인자가 대상이다.
 *
 * <pre>
 *   .\gradlew.bat seedLocal   (SeedMain local)
 *   .\gradlew.bat seedProd    (SeedMain prod)
 * </pre>
 *
 * <ul>
 *   <li>{@code local}: 접속 설정의 원본은 {@code src/main/resources/application-local.yml}이고, 부하 테스트 회원·회차를 기본으로 함께 만든다.
 *   <li>{@code prod}: 접속 설정은 {@code SPRING_DATASOURCE_URL} / {@code SPRING_DATASOURCE_USERNAME} /
 *       {@code SPRING_DATASOURCE_PASSWORD} 환경변수에서만 온다. 하나라도 없으면 적재를 시작하기 전에 실패한다. RDS의 TLS 설정은 JDBC URL에 포함한다. <b>테이블
 *       생성과 데이터 적재는 별개다</b> — 이미 준비된 테이블에 넣기만 하고, 테이블을 만들거나 지우거나 불완전한 데이터를 자동으로 고치지 않는다. 기본 적재 대상은 공연 데이터뿐이고 테스트 회원·부하
 *       테스트 회차는 {@code -Dseed.load-test-members.count} / {@code -Dseed.load-test-fixture.performance-count}를 명시할 때만
 *       만든다. 테스트 회원은 비밀번호 없이 만든다 — 부하 테스트는 회원 ID로 서명한 합성 access token을 쓴다.
 * </ul>
 *
 * <p>대상이 없거나 모르는 값이면 아무것도 하지 않고 종료 코드 1로 끝난다. 실행 본체는 {@link SeedProgram}, 실행 순서와 사전 조건은 {@code seed/README.md}가 원본이다.
 */
public final class SeedMain {
    private SeedMain() {}

    public static void main(final String[] args) {
        System.exit(
                switch (args.length == 0 ? "" : args[0]) {
                    case "local" -> local();
                    case "prod" -> prod(System.getenv());
                    default -> {
                        System.err.println("[시드 실패] 대상을 첫 인자로 주세요: local 또는 prod");
                        yield 1;
                    }
                });
    }

    /** 테스트가 실제 실행 경로를 그대로 밟을 수 있도록 package 범위로 둔다. */
    static int local() {
        return SeedProgram.execute(SeedTarget.LOCAL, SeedSettings::load);
    }

    /** 환경변수를 주입받는다. 테스트는 실제 프로세스 환경을 바꾸지 않고 같은 경로를 밟는다. */
    static int prod(final Map<String, String> environment) {
        return SeedProgram.execute(SeedTarget.PROD, () -> SeedSettings.forProd(environment));
    }
}
