package com.ticket;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.persistence.Entity;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;

import com.ticket.member.api.AuthenticatedMember;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTag;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

/**
 * 모든 module에 똑같이 적용되는 구조 관례를 한곳에서 강제한다.
 *
 * <p><b>규칙은 package 위치가 아니라 역할 이름을 본다.</b> 배치가 module마다 다르기 때문이다 — 작은 module은 {@code member.usecase}처럼 역할을 module 바로
 * 아래에서 드러내고, 큰 booking은 {@code booking.order.usecase}처럼 업무를 먼저 드러낸다. 그래서 {@code com.ticket.<module>.<layer>..}라는 고정 경로
 * 대신 {@code ..usecase..}/{@code ..persistence..} 같은 역할 패턴으로 검사한다. 새 capability가 생겨도 규칙 목록을 고칠 일이 없고, 어느 깊이에 두든 같은 방향
 * 규칙이 걸린다.
 *
 * <p><b>여기 있는 규칙은 "어느 module에서든 같은 뜻인 것"뿐이다</b> — 계층 방향, 공개면 순수성, module 경계. 특정 BC의 사정을 아는 규칙은 그 BC의 테스트에 남고, 이미 다른
 * 테스트가 덮는 것(package cycle, 공개면 밖 참조와 shared의 업무 module 역참조 — 뒤의 둘은 각 module의 {@code allowedDependencies}를 Modulith
 * {@code verify()}가 강제한다)은 여기 두지 않는다.
 *
 * <p>JUnit {@code @Tag}는 {@code @Test} 메서드를, ArchUnit {@code @ArchTag}는 {@code @ArchTest} 규칙을 {@code architectureTest}에
 * 넣는다. ArchUnit 엔진은 {@code @Tag}를 읽지 않으므로 둘 다 붙인다.
 *
 * <p>역할 package가 없는 곳({@code security}, {@code booking.admission})은 방향 규칙의 대상이 아니다 — 근거는
 * {@code docs/adr/0013-layer-first-package-layout-and-security-owns-authentication.md}다.
 *
 * <p><b>Querydsl Q-type 주의.</b> Q-type은 {@code build/generated/sources/annotationProcessor} 아래에 생성되지만 package는 원본
 * entity와 같아서({@code com.ticket.booking.order.domain.QOrder}) 여기 분석 대상에 그대로 들어온다. 지금 규칙들은 "무엇을 참조하면 안 되는가" 형태라 Q-type이
 * 걸리지 않는다. 이름 관례나 "public 필드 금지" 같은 규칙을 뒤에 추가한다면 Q-type을 먼저 제외해야 한다.
 */
@AnalyzeClasses(
        packages = "com.ticket",
        importOptions = {ImportOption.DoNotIncludeTests.class})
@SuppressWarnings("NonAsciiCharacters")
@Tag("architecture")
@ArchTag("architecture")
class ArchitectureRulesTest {

    /** 업무 module이다. {@code security}·{@code shared}는 기술 module이라 따로 다룬다. */
    private static final List<String> BUSINESS_MODULES =
            List.of("booking", "show", "venue", "like", "member", "payment");

    private static final Path MAIN_SOURCE_ROOT = Path.of("src", "main", "java", "com", "ticket");

    /** 규칙 회귀 검증용 fixture다. 운영 규칙 평가({@code @AnalyzeClasses})는 test class를 빼므로 여기에만 들어온다. */
    private static final JavaClasses ARCH_FIXTURES = new ClassFileImporter().importPackages("com.ticket.archfixture");
    /** {@code @RestController} fixture는 component scan에 걸리지 않게 com.ticket 밖에 둔다. */
    private static final JavaClasses PRINCIPAL_FIXTURES =
            new ClassFileImporter().importPackages("archfixture.principal");

    // ---------------------------------------------------------------- 공개면 스냅샷

    /**
     * 의도적으로 공개한 named interface 목록이다.
     *
     * <p>{@code allowedDependencies}는 "무엇을 열어도 되는가"의 상한이고 이 목록은 "지금 실제로 무엇이 열려 있는가"다. 새 {@code @NamedInterface}가 PR에서
     * 조용히 추가되면 여기서 실패한다 — 공개면이 늘어나는 것은 의식적인 결정이어야 한다.
     *
     * <p>공개면 밖 참조 금지 자체는 이 목록이 아니라 각 module의 {@code allowedDependencies}와 {@code ModularityTests}의 Modulith
     * {@code verify()}가 강제한다.
     */
    private static final Set<String> EXPOSED_NAMED_INTERFACES = Set.of(
            "booking :: api",
            "like :: api",
            "member :: api",
            "security :: api",
            "shared :: api",
            "shared :: config",
            "shared :: exception",
            "shared :: jpa",
            "shared :: web",
            "show :: api",
            "venue :: api");

    // ---------------------------------------------------------------- 역할 이름

    // 역할 이름은 com.ticket 안에서만 뜻이 있다. 접두사를 빼면 jakarta.persistence처럼 같은 segment를 가진 외부
    // package까지 걸려 "domain이 persistence를 참조한다"는 거짓 위반이 나온다.

    /** 업무 규칙과 상태. */
    private static final String DOMAIN = "com.ticket..domain..";

    /** 요청 단위 조립과 트랜잭션 경계. */
    private static final String USECASE = "com.ticket..usecase..";

    /** 커밋 이후 후속 처리 조율. use case와 같은 쪽(안)이다. */
    private static final String EVENT = "com.ticket..event..";

    /** 밖을 부르는 출력 계약. */
    private static final String PORT = "com.ticket..port..";

    /** Spring Data가 구현하지 않는 저장 구현(Redis 등)과 local DB 조회 Repository 구현. */
    private static final String PERSISTENCE = "com.ticket..persistence..";

    /** HTTP 진입점. */
    private static final String ENDPOINT = "com.ticket..endpoint..";

    /**
     * 규칙 대상에서 빼는 클래스다.
     *
     * <ol>
     *   <li><b>Querydsl Q-type</b>: entity와 같은 package에 생성되므로 {@code ..domain..}에 그대로 들어오지만 사람이 쓴 코드가 아니고 당연히 Querydsl을
     *       참조한다. {@code @Generated}는 SOURCE retention이라 bytecode에 남지 않아 이름으로 가른다 — {@code Q} 다음이 대문자인 것만 잡으므로
     *       {@code QueueMode} 같은 실제 타입은 걸리지 않는다.
     *   <li><b>바깥 역할 package 안의 클래스</b>: {@code ..event.persistence}처럼 안쪽 역할 package 아래에 구현이 있으면, 그 구현이 자기 package를
     *       참조한다며 규칙이 항상 실패한다. 구현은 구현 규칙으로 본다.
     * </ol>
     */
    private static final DescribedPredicate<JavaClass> GENERATED_OR_IMPLEMENTATION = describe(
            "Querydsl Q-type이거나 persistence/endpoint 구현",
            clazz -> clazz.getSimpleName().matches("Q[A-Z].*")
                    || resideInAnyPackage(PERSISTENCE, ENDPOINT).test(clazz));

    /**
     * {@code JPAQueryFactory}를 주입받는 class — 즉 DB를 직접 읽는 구체 Query다.
     *
     * <p>이름({@code *QuerydslRepository})이 아니라 실제로 무엇을 갖고 있는지로 가른다 — 이름 규칙은 새 조회가 다른 이름을 달면 조용히 빠진다.
     */
    private static final DescribedPredicate<JavaClass> DB_QUERY = describe(
            "JPAQueryFactory로 DB를 직접 읽는 Query",
            clazz -> clazz.getAllFields().stream()
                    .anyMatch(field -> field.getRawType().getName().equals("com.querydsl.jpa.impl.JPAQueryFactory")));

    /**
     * use case가 직접 불러도 되는 {@code persistence} 클래스다 — Querydsl 조회와 그 안에 중첩된 읽기 모델.
     *
     * <p>{@code persistence}에는 두 종류가 있다. 하나는 Spring Data가 구현하지 않는 계약의 저장 구현(Redis 등)이고, 다른 하나는 동적 조건·커서 페이징·집계를
     * Querydsl로 조립하는 조회다. 앞의 것은 domain 계약 뒤에 있어야 하고(구현 선택은 persistence가 갖는다), 뒤의 것은 화면이 요구하는 SQL 그 자체라 계약을 한 겹 더 두어도 읽을
     * 것이 늘지 않는다. JPA로 끝나는 aggregate 저장과 고정 조회는 {@code persistence}에 없다 — domain {@code *Repository}를 Spring Data가 직접
     * 구현한다.
     *
     * <p>둘을 <b>이름 하나로만</b> 가르지 않는다. {@code *QuerydslRepository}라는 이름과 {@code JPAQueryFactory}를 실제로 갖고 있다는
     * 사실({@link #DB_QUERY})을 함께 본다 — 이름만 보면 저장 adapter가 같은 이름을 달 때 조용히 열리고, 필드만 보면 Querydsl을 쓰는 저장 adapter까지 함께 열린다.
     *
     * <p>중첩 타입은 자기 최상위 클래스로 판정한다. 조회가 자기 projection record를 안에 두기 때문이다.
     */
    private static final DescribedPredicate<JavaClass> QUERY_REPOSITORY =
            describe("persistence의 Querydsl 조회(중첩 읽기 모델 포함)", clazz -> {
                final JavaClass topLevel = topLevelOf(clazz);
                return resideInAPackage(PERSISTENCE).test(topLevel)
                        && topLevel.getSimpleName().endsWith("QuerydslRepository")
                        && DB_QUERY.test(topLevel);
            });

    /**
     * 지금 실제로 use case에 열려 있는 조회 Repository다.
     *
     * <p>{@link #QUERY_REPOSITORY}는 "무엇을 열어도 되는가"의 규칙이고 이 목록은 "지금 무엇이 열려 있는가"다. 새 Querydsl 조회가 PR에서 조용히 늘면 여기서 실패한다 —
     * {@code persistence}를 use case에 여는 것은 의식적인 결정이어야 한다.
     */
    private static final Set<String> APPROVED_QUERY_REPOSITORIES =
            Set.of("com.ticket.show.persistence.ShowQuerydslRepository");

    private static JavaClass topLevelOf(final JavaClass clazz) {
        JavaClass current = clazz;
        while (current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current;
    }

    /** 규칙이 이름을 아는 역할이다. 하나라도 소스 트리에서 사라지면 규칙이 조용히 비어 버리므로 존재를 따로 확인한다. */
    private static final List<String> ROLE_DIRECTORY_NAMES =
            List.of("domain", "usecase", "event", "port", "persistence", "endpoint");

    // ---------------------------------------------------------------- 계층 방향

    @ArchTest
    static final ArchRule domain은_조립_저장_HTTP를_모른다 = noClasses()
            .that(resideInAPackage(DOMAIN).and(not(GENERATED_OR_IMPLEMENTATION)))
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(USECASE, EVENT, PERSISTENCE, ENDPOINT)
            .because("domain은 업무 규칙과 상태만 안다 — 조립·저장·HTTP를 모른다");

    /**
     * 조립은 저장 구현과 HTTP를 모른다. <b>예외는 같은 module의 조회 Repository 하나다</b>({@link #QUERY_REPOSITORY}).
     *
     * <p>Querydsl 동적 조회는 구현을 바꿔 끼울 일이 아니라 화면이 요구하는 SQL 그 자체라 계약 없이 use case에 연다. Spring Data/JPQL로 끝나는 고정 조회는 이 예외가 아니다
     * — domain {@code *Repository}가 Spring Data를 확장하고 Spring Data가 직접 구현하므로 애초에 {@code persistence}에 없다(2026-10-07, ADR
     * 0019 갱신). <b>그 밖의 {@code persistence} 구현(Redis 등)에 대한 직접 접근 금지는 그대로다</b> — 저장은 domain 계약 뒤에 있어야 한다.
     *
     * <p>다른 module의 조회 Repository는 여기서 열리지 않는다. 공개면 밖 참조는 {@code ModularityTests}의 Modulith {@code verify()}가 이미 전부
     * 막는다.
     */
    @ArchTest
    static final ArchRule usecase와_event는_저장_구현과_HTTP를_모른다 = noClasses()
            .that(resideInAnyPackage(USECASE, EVENT).and(not(GENERATED_OR_IMPLEMENTATION)))
            .should()
            .dependOnClassesThat(resideInAPackage(PERSISTENCE)
                    .and(not(QUERY_REPOSITORY))
                    .or(resideInAPackage(ENDPOINT))
                    .as("저장 구현(조회 Repository 제외)이거나 HTTP"))
            .because("조립은 계약(domain repository·output port)과 같은 module의 조회 Repository로만 밖을 부른다"
                    + " — 저장 구현 선택은 persistence가 갖는다");

    @ArchTest
    static final ArchRule 출력_port는_구현과_HTTP를_모른다 = noClasses()
            .that(resideInAPackage(PORT).and(not(GENERATED_OR_IMPLEMENTATION)))
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(PERSISTENCE, ENDPOINT)
            .because("출력 port는 밖을 부르는 계약이다 — 계약이 구현을 알면 계약과 구현을 나눈 이유가 사라진다");

    @ArchTest
    static final ArchRule endpoint는_저장_구현을_모른다 = noClasses()
            .that()
            .resideInAPackage(ENDPOINT)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(PERSISTENCE)
            .because("endpoint는 use case를 부른다 — 저장 기술을 직접 고르지 않는다");

    @ArchTest
    static final ArchRule endpoint는_Repository를_직접_부르지_않는다 = noClasses()
            .that()
            .resideInAPackage(ENDPOINT)
            .should()
            .dependOnClassesThat()
            .haveNameMatching(".*(Repository|RepositoryAdapter|Query)")
            .orShould()
            .dependOnClassesThat()
            .resideInAnyPackage("org.springframework.data.jpa..", "com.querydsl..")
            .because("HTTP endpoint는 application use case를 부른다 — 조회를 직접 부르면 트랜잭션 경계와" + " 권한 판정이 함께 빠진다");

    /**
     * 업무 쪽 코드가 저장·락 <b>구현 라이브러리</b>를 직접 알지 않게 한다.
     *
     * <p>{@code jakarta.persistence}와 {@code org.springframework.data}는 일부러 뺐다. 이 프로젝트의 domain은 JPA entity 자체이고
     * auditing도 Spring Data가 준다 — 여기서 막으면 지금 구조를 통째로 부정하게 된다. 반면 Querydsl과 Redisson은 조회 표현과 락 임대 방식이라, 업무 코드가 알면 그 선택에
     * 묶인다.
     *
     * <p><b>{@code persistence}는 대상이 아니다.</b> 저장 adapter와 Querydsl 조회가 local DB 접근 구현을 소유하므로 Querydsl·JPA를 직접 쓴다. 대신
     * {@link #query는_다른_업무_module을_조합하지_않는다}가 조회가 다른 module을 조합하는 것을 막는다.
     */
    @ArchTest
    static final ArchRule 업무_코드는_Querydsl과_Redisson을_모른다 = noClasses()
            .that(resideInAnyPackage(DOMAIN, USECASE, EVENT, PORT).and(not(GENERATED_OR_IMPLEMENTATION)))
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.querydsl..", "org.redisson..")
            .because("조회 표현과 락 임대 방식은 persistence가 고른다 — 업무 코드가 알면 바꿀 때 함께 바뀐다");

    /**
     * 업무 쪽 코드가 <b>HTTP 표현·문서화 기술</b>을 직접 알지 않게 한다. 그 관심사는 {@code endpoint}가 소유한다.
     *
     * <p><b>Jackson({@code com.fasterxml.jackson..})은 일부러 뺐다.</b> 이 저장소는 use case의 중첩 record가 곧 최종 응답
     * 항목이고({@code docs/coding-guidelines.md}의 "Use case와 중간 타입"), endpoint에 응답 DTO를 따로 두지 않는다. 그래서 공개 JSON 이름을 고정하는
     * {@code @JsonProperty}가 show·like의 use case record에 붙는다 — ADR 0007·0008이 "옛 JSON 이름을 유지한다"고 기록한 결정의 결과다. 여기서 막으면
     * 계층마다 DTO를 만들게 되어 그 기준을 정면으로 거스른다. Jackson을 걷어내려면 그 구조 결정을 먼저 뒤집어야 하고, 그것은 별도 결정이다.
     *
     * <p>나머지 넷은 지금 업무 계층에 한 건도 없다 — 규칙이 새로 막는 것이 아니라 이미 지켜진 상태를 고정한다.
     */
    @ArchTest
    static final ArchRule 업무_코드는_HTTP와_문서화_기술을_모른다 = noClasses()
            .that(resideInAnyPackage(DOMAIN, USECASE, EVENT, PORT).and(not(GENERATED_OR_IMPLEMENTATION)))
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "io.swagger..", "org.springdoc..", "org.springframework.web..", "org.springframework.http..")
            .because("HTTP 표현과 API 문서화는 endpoint가 소유한다 — 업무 코드가 알면 전송 방식에 묶인다");

    /**
     * 컨트롤러가 받는 인증 주체는 SecurityContext에서만 온다.
     *
     * <p>{@code AuthenticatedMember}는 record다. {@code @AuthenticationPrincipal}이 빠지면 Spring MVC가 그 파라미터를
     * {@code @ModelAttribute}로 보고 요청 쿼리({@code ?memberId=2&role=ADMIN})로 채운다 — 로그인한 누구나 다른 회원 행세를 할 수 있다. 컴파일도 테스트도 그대로
     * 통과하므로 규칙으로 막는다.
     */
    @ArchTest
    static final ArchRule 컨트롤러의_AuthenticatedMember에는_AuthenticationPrincipal이_붙는다 = methods()
            .that()
            .areDeclaredInClassesThat()
            .areMetaAnnotatedWith(Controller.class)
            .should(bindAuthenticatedMemberFromPrincipal())
            .because("인증 주체를 요청 파라미터로 채우면 다른 회원 행세가 된다");

    private static ArchCondition<JavaMethod> bindAuthenticatedMemberFromPrincipal() {
        return new ArchCondition<>("AuthenticatedMember 파라미터에 @AuthenticationPrincipal을 붙인다") {
            @Override
            public void check(final JavaMethod method, final ConditionEvents events) {
                for (final JavaParameter parameter : method.getParameters()) {
                    if (parameter.getRawType().isEquivalentTo(AuthenticatedMember.class)
                            && !parameter.isAnnotatedWith(AuthenticationPrincipal.class)) {
                        events.add(SimpleConditionEvent.violated(
                                method,
                                method.getFullName() + "의 " + parameter.getIndex()
                                        + "번째 AuthenticatedMember 파라미터에 @AuthenticationPrincipal이 없다"));
                    }
                }
            }
        };
    }

    // ---------------------------------------------------------------- module 경계

    /**
     * DB 조회 구현은 자기 module의 DB만 본다.
     *
     * <p>조회가 다른 module의 공개 API를 불러 결과를 합치기 시작하면 그 조합이 어디서 일어나는지가 조회 구현 안으로 숨는다. 표시값 조합은 use case·service가 한다 —
     * {@code GetShowDetailUseCase}가 venue 이름을, {@code PerformanceSnapshotService}가 venue 좌석 주소를 붙이는 것이 그 자리다.
     */
    @ArchTest
    static final ArchRule query는_다른_업무_module을_조합하지_않는다 = combine(
            BUSINESS_MODULES,
            module -> queryReadsOnlyOwnModule(
                    module,
                    BUSINESS_MODULES.stream()
                            .filter(other -> !other.equals(module))
                            .toList()));

    /**
     * {@link #query는_다른_업무_module을_조합하지_않는다}의 module 한 개짜리 규칙이다. 회귀 검증이 같은 factory를 쓴다.
     *
     * <p>대상은 package 위치가 아니라 <b>DB를 직접 읽는 클래스</b>({@link #DB_QUERY})다. 조회 구현이 어느 package에 있든 같은 검사가 걸리고, Querydsl을 쓰는
     * 저장 adapter도 함께 덮인다. 조회 결과는 다른 module의 공개 값 타입({@code venue.api.VenueSnapshot} 등)을 담을 수 있고 담아야 한다 — 막아야 하는 것은 조회
     * 구현이 다른 module을 불러 결과를 합치는 것이다.
     */
    private static ArchRule queryReadsOnlyOwnModule(final String module, final List<String> otherModules) {
        return noClasses()
                .that(resideInAPackage("com.ticket." + module + "..").and(DB_QUERY))
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(otherModules.stream()
                        .map(other -> "com.ticket." + other + "..")
                        .toArray(String[]::new))
                .because(module + "의 조회 구현은 자기 DB만 조회한다 — 다른 module의 정보 조합은 use case가 한다")
                // member·payment처럼 DB 조회 구현이 없는 module도 목록에 있다. 없는 것은 위반이 아니다.
                .allowEmptyShould(true);
    }

    /**
     * 업무 module(BC)의 {@code domain}은 다른 BC를 모른다. 조합은 그 BC의 {@code usecase}가 상대 BC의 공개 계약을 불러서 한다.
     *
     * <p>대상 패턴 {@code com.ticket.<bc>..domain..}은 module 직속({@code member.domain})과 capability
     * 아래({@code booking.order.domain})를 함께 잡는다. {@code shared}는 모든 module에 허용된 기술 module이라 대상이 아니다. module 사이 의존 자체는
     * {@code ModularityTests}가 막고, 이 규칙은 그 의존이 domain으로 새는 것만 막는다(ADR 0006).
     */
    @ArchTest
    static final ArchRule BC_domain은_다른_BC를_참조하지_않는다 =
            combine(BUSINESS_MODULES, ArchitectureRulesTest::domainDoesNotDependOnOtherBc);

    private static ArchRule domainDoesNotDependOnOtherBc(final String bc) {
        return noClasses()
                .that()
                .resideInAPackage("com.ticket." + bc + "..domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(BUSINESS_MODULES.stream()
                        .filter(other -> !other.equals(bc))
                        .map(other -> "com.ticket." + other + "..")
                        .toArray(String[]::new))
                .because(bc + ".domain은 다른 Bounded Context를 몰라야 한다 — 조합은 " + bc + "의 usecase가 상대 BC의 공개 계약을 호출해서 한다");
    }

    // ---------------------------------------------------------------- 공개면 순수성

    @ArchTest
    static final ArchRule api에는_구현_bean을_두지_않는다 = noClasses()
            .that()
            .resideInAPackage("..api..")
            .should()
            .beAnnotatedWith(Service.class)
            .orShould()
            .beAnnotatedWith(Component.class)
            .orShould()
            .beAnnotatedWith(Repository.class)
            .orShould()
            .beAnnotatedWith(Configuration.class)
            .orShould()
            .beAnnotatedWith(Controller.class)
            .orShould()
            .beAnnotatedWith(RestController.class)
            .orShould()
            .beAnnotatedWith(Entity.class)
            .because("api는 다른 module이 읽는 계약면이다 — 구현 bean이 여기 있으면 계약과 구현의 경계가 사라진다");

    @ArchTest
    static final ArchRule api는_구현_기술을_모른다 = noClasses()
            .that()
            .resideInAPackage("..api..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "jakarta.persistence..",
                    "org.springframework.data..",
                    "com.querydsl..",
                    "org.redisson..",
                    "org.springframework.web..",
                    PERSISTENCE,
                    ENDPOINT)
            .because("api는 interface·record·enum 같은 계약만 갖는다 — 저장 기술이나 HTTP 타입이 새면 호출하는" + " module이 그 선택에 묶인다");

    // ---------------------------------------------------------------- 검사 대상이 비지 않았는지

    /**
     * 역할 이름이 소스 트리에 실제로 있는지 확인한다.
     *
     * <p>위 규칙들은 {@code ..usecase..} 같은 패턴을 쓴다. 그 이름의 package가 하나도 없으면 ArchUnit이 빈 집합을 검사하며 조용히 통과한다 — 검사되지 않는 것과 통과하는
     * 것이 똑같아 보인다. 이름이 사라졌다면 규칙도 함께 고쳐야 한다는 뜻이다.
     */
    @Test
    void 규칙이_쓰는_역할_package가_실제로_존재한다() {
        final Set<String> present = roleDirectoryNames();

        assertThat(present)
                .as("규칙이 이름으로 가리키는 역할 package — 하나라도 없으면 그 규칙은 아무것도 검사하지 않는다")
                .containsAll(ROLE_DIRECTORY_NAMES);
        for (final String module : BUSINESS_MODULES) {
            assertThat(MAIN_SOURCE_ROOT.resolve(module))
                    .as("%s module 디렉터리", module)
                    .isDirectory();
        }
        assertThat(MAIN_SOURCE_ROOT.resolve("member").resolve("api"))
                .as("api 공개면이 실제로 있어야 api 규칙이 의미를 갖는다")
                .isDirectory();
    }

    private static Set<String> roleDirectoryNames() {
        try (Stream<Path> directories = Files.walk(MAIN_SOURCE_ROOT)) {
            return directories
                    .filter(Files::isDirectory)
                    .map(directory -> directory.getFileName().toString())
                    .collect(Collectors.toCollection(TreeSet::new));
        } catch (final IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @Test
    void 공개된_named_interface는_승인된_목록과_일치한다() {
        final Set<String> exposed = ApplicationModules.of(TicketApplication.class).stream()
                .flatMap(module -> module.getNamedInterfaces().stream()
                        .filter(named -> !named.isUnnamed())
                        .map(named -> module.getIdentifier() + " :: " + named.getName()))
                .collect(Collectors.toSet());

        assertThat(exposed)
                .as("공개면이 늘거나 줄면 이 목록도 함께 바꾼다 — 왜 바꾸는지는 PR이 설명한다")
                .containsExactlyInAnyOrderElementsOf(EXPOSED_NAMED_INTERFACES);
    }

    // ---------------------------------------------------------------- null 정책

    /**
     * 모든 first-party production package가 null 정책을 명시하는지 확인한다.
     *
     * <p>{@code @NullMarked}는 하위 package로 전파되지 않는다. package 하나를 새로 만들면서 {@code package-info.java}를 빼먹으면 그 package만 조용히
     * 검사 대상에서 빠지고, NullAway는 아무 말도 하지 않는다 — 검사되지 않는 것과 통과하는 것이 똑같아 보인다. 그래서 소스 트리를 직접 읽어 확인한다.
     *
     * <p>파싱하지 않고 문자열로 확인한다. 정확한 파서를 직접 만드는 쪽이 이 검사가 잡으려는 실수보다 깨지기 쉽다.
     */
    @Test
    void 모든_production_package가_null_정책을_선언한다() {
        final List<String> missing = new ArrayList<>();

        try (Stream<Path> directories = Files.walk(MAIN_SOURCE_ROOT)) {
            for (final Path directory : directories.filter(Files::isDirectory).toList()) {
                if (!hasJavaSource(directory)) {
                    continue;
                }
                final Path packageInfo = directory.resolve("package-info.java");
                if (!Files.exists(packageInfo)) {
                    missing.add(directory + " (package-info.java 없음)");
                    continue;
                }
                final String source = Files.readString(packageInfo, StandardCharsets.UTF_8);
                if (!source.contains("@NullMarked")) {
                    missing.add(directory + " (@NullMarked 없음)");
                }
            }
        } catch (final IOException exception) {
            throw new UncheckedIOException(exception);
        }

        assertThat(missing)
                .as("production package는 package-info.java에 @NullMarked를 선언한다")
                .isEmpty();
    }

    private static boolean hasJavaSource(final Path directory) {
        try (Stream<Path> files = Files.list(directory)) {
            return files.anyMatch(file -> file.getFileName().toString().endsWith(".java")
                    && !file.getFileName().toString().equals("package-info.java"));
        } catch (final IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // ---------------------------------------------------------------- 규칙 회귀 검증

    /**
     * 위 규칙들이 허용 사례와 위반 사례를 실제로 가르는지 확인한다.
     *
     * <p>구조 규칙은 조용히 아무것도 검사하지 않는 쪽으로 무너진다 — 패턴이 빗나가면 위반이 있어도 통과한다. 조회 구현이 {@code query}에서 {@code persistence}로 옮겨 간 것이
     * 바로 그런 변화였다. 그래서 {@code com.ticket.archfixture}에 허용·위반 사례를 한 쌍씩 두고 규칙을 직접 평가한다.
     */
    @Test
    void 조회_규칙이_허용_사례와_위반_사례를_구별한다() {
        assertThat(violationsOf(업무_코드는_Querydsl과_Redisson을_모른다))
                .as("use case의 Querydsl 직접 사용은 여전히 잡는다")
                .anyMatch(detail -> detail.contains("QuerydslUsingFixtureUseCase"))
                .as("persistence의 조회 Repository가 Querydsl을 쓰는 것은 허용한다")
                .noneMatch(detail -> detail.contains("AllowedFixtureQuerydslRepository"));

        assertThat(violationsOf(queryReadsOnlyOwnModule("archfixture.left", List.of("archfixture.right"))))
                .as("조회 구현이 다른 module의 공개 API로 결과를 조합하면 잡는다")
                .anyMatch(detail -> detail.contains("CrossModuleFixtureQuerydslRepository"))
                .noneMatch(detail -> detail.contains("AllowedFixtureQuerydslRepository"));
    }

    /**
     * use case에 열리는 {@code persistence} 면이 조회 Repository까지인지 확인한다.
     *
     * <p>이 규칙은 "persistence 전체 금지"에서 "조회 Repository만 예외"로 좁혀졌다. 예외가 저장 adapter까지 번지면 규칙이 사실상 사라지므로, 허용 사례와 위반 사례를
     * fixture로 함께 고정한다.
     */
    @Test
    void use_case는_persistence에서_조회_Repository만_부를_수_있다() {
        assertThat(violationsOf(usecase와_event는_저장_구현과_HTTP를_모른다))
                .as("use case가 저장 adapter를 직접 부르면 잡는다")
                .anyMatch(detail -> detail.contains("StorageAdapterUsingFixtureUseCase"))
                .as("use case가 같은 module의 조회 Repository를 부르는 것은 허용한다")
                .noneMatch(detail -> detail.contains("left.usecase.FixtureUseCase"));
    }

    /** 지금 use case에 열려 있는 조회 Repository가 승인된 목록과 같은지 확인한다. */
    @ArchTest
    static void use_case에_열린_조회_Repository는_승인된_목록과_일치한다(final JavaClasses classes) {
        final Set<String> open = classes.stream()
                .filter(clazz -> clazz.getEnclosingClass().isEmpty())
                .filter(QUERY_REPOSITORY)
                .map(JavaClass::getFullName)
                .collect(Collectors.toSet());

        assertThat(open)
                .as("조회 Repository가 늘거나 이름이 바뀌면 이 목록도 함께 바꾼다 — 왜 바꾸는지는 PR이 설명한다")
                .containsExactlyInAnyOrderElementsOf(APPROVED_QUERY_REPOSITORIES);
    }

    @Test
    void endpoint_규칙이_구체_Query_직접_호출을_잡고_읽기_모델_참조는_허용한다() {
        assertThat(violationsOf(endpoint는_Repository를_직접_부르지_않는다))
                .as("endpoint가 use case를 건너뛰고 구체 Query를 부르면 잡는다 — 옛 이름(QueryPort)만 보면 놓친다")
                .anyMatch(detail -> detail.contains("QueryCallingFixtureController"))
                .as("endpoint가 use case가 소유한 응답 record를 쓰는 것은 허용한다")
                .noneMatch(detail -> detail.contains("ReadModelFixtureController"));
    }

    @Test
    void 인증_주체_규칙이_어노테이션_누락을_잡는다() {
        assertThat(컨트롤러의_AuthenticatedMember에는_AuthenticationPrincipal이_붙는다
                        .evaluate(PRINCIPAL_FIXTURES)
                        .getFailureReport()
                        .getDetails())
                .as("@AuthenticationPrincipal 없는 AuthenticatedMember 파라미터를 잡는다")
                .anyMatch(detail -> detail.contains("MissingPrincipalFixtureController"))
                .as("@AuthenticationPrincipal이 붙은 파라미터는 허용한다")
                .noneMatch(detail -> detail.contains("AnnotatedPrincipalFixtureController"));
    }

    /** 규칙을 fixture에 대해 평가해 위반 목록만 꺼낸다. 규칙 자체는 운영 코드에 대해 {@code @ArchTest}가 따로 돌린다. */
    private static List<String> violationsOf(final ArchRule rule) {
        return rule.evaluate(ARCH_FIXTURES).getFailureReport().getDetails();
    }

    // ---------------------------------------------------------------- helper

    /** module마다 같은 모양의 규칙을 만들어 하나로 합친다. 규칙을 module 수만큼 손으로 복사하면 module이 늘 때 조용히 빠진다 — 목록 상수 하나만 고치면 되게 한다. */
    private static ArchRule combine(final List<String> modules, final Function<String, ArchRule> factory) {
        CompositeArchRule composite = null;
        for (final String module : new LinkedHashSet<>(modules)) {
            final ArchRule rule = factory.apply(module);
            composite = composite == null ? CompositeArchRule.of(rule) : composite.and(rule);
        }
        if (composite == null) {
            throw new IllegalStateException("검사할 module이 없다");
        }
        return composite;
    }
}
