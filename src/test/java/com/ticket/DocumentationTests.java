package com.ticket;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * module 구조 문서를 생성한다.
 *
 * <p>{@code spring-modulith-docs}는 {@code spring-modulith-starter-test}가 test classpath로 이미 끌어오므로 {@code build.gradle}에
 * 별도 의존을 추가하지 않는다.
 *
 * <p>{@link ApplicationModules}를 만드는 방식이 {@code com.ticket.ModularityTests}와 같아야 한다 — 문서화 대상도 구조 검증 대상과 같아야 하기 때문이다. 제외
 * predicate를 두지 않는 이유도 그 클래스 javadoc에 있다.
 *
 * <p>결과물은 {@code build/spring-modulith-docs} 아래에 생성되는 CI artifact다. {@code build/}는 {@code .gitignore} 대상이라 source로
 * commit되지 않는다 — 매 실행마다 코드로부터 다시 만든다. 결과물이 비면 CI 업로드 단계({@code if-no-files-found: error})가 실패한다.
 */
class DocumentationTests {
    private static final String OUTPUT_FOLDER = "build/spring-modulith-docs";

    @Test
    void 전체_dependency_diagram과_module_canvas를_생성한다() {
        final ApplicationModules modules = ApplicationModules.of(TicketApplication.class);

        new Documenter(modules, Documenter.Options.defaults().withOutputFolder(OUTPUT_FOLDER)).writeDocumentation();
    }
}
