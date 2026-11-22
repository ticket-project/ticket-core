# 아키텍처 기준

Ticket Core의 **현재 구조 — 모듈 책임과 의존성 방향 — 의 단일 기준**이다. 모듈 집합과 승인된 의존
DAG의 원본은 `com.ticket.ModularityTests`, 공개 named interface의 원본은
`com.ticket.ArchitectureRulesTest`다. 이 문서는 그 코드가 말하지 않는 이유와 규칙만 적는다.

## 원칙

- Ticket Core는 **단일 Gradle Spring Boot 프로젝트**다. 모듈 경계는 Gradle subproject가 아니라
  **Spring Modulith의 Application Module**이 강제한다. `com.ticket`의 직접 하위 패키지가 닫힌
  모듈이다.
- **업무 Application Module은 Bounded Context 또는 독립적으로 캡슐화할 가치가 있는 supporting
  business capability와 정렬한다.** `shared`와 `security`는 BC가 아닌 기술 모듈이다. 공유 계약은
  `shared.api`·`shared.web`·`shared.exception`·`shared.jpa`, 공통 실행 설정은 `shared.config`,
  인증·인가와 그 조립은 `security`에 둔다. `shared.config`는 shared 내부 설정이고 `CorsProperties` 타입 하나만
  `shared :: config`로 공개한다 — security의 HTTP 설정과 booking의 WebSocket 설정이 같은 CORS origin을 읽는다.
- **다른 모듈이 쓰는 공개 계약은 `<module>.api`에 두고 `@NamedInterface("api")`로 선언한다.** 작은
  interface와 불변 `record` snapshot, enum만 두고 구현은 그 밖의 패키지에 둔다. 현재 예외는 `shared.api`의
  상태 없는 final class 둘이다 — 캐시 이름 상수 `CacheNames`, use case 입력의 필수·양수 판정 `InputChecks`. 별도 `internal` 계층은
  두지 않는다 — Modulith는 root 밖의 하위 패키지를 이름과 무관하게 내부로 취급한다. 어떤 모듈도
  `Type.OPEN`으로 선언하지 않는다. 공개할 계약이 없는 모듈에는 `api`를 만들지 않는다. `booking`의
  `OrderTerminated`·`OrdersExpired`만 root에 남는다 — FQCN이 `EVENT_PUBLICATION.event_type`에 저장된
  값이라 옮기면 미완료 publication이 재처리되지 않는다.
- **`allowedDependencies`는 모듈 전체가 아니라 named interface 단위로 적는다**(`"show :: api"`).
  `shared :: *` 와일드카드는 쓰지 않는다. 무엇을 실제로 여는지가 선언에 남는다.
- **cross-module JPA 연관관계와 DB FK는 금지한다.** 다른 모듈의 aggregate를 참조해야 하면 `long`
  같은 scalar ID 컬럼만 갖는다.
- **모듈을 넘는 조회·명령은 상대 모듈이 공개한 API로만 한다.** 다른 모듈의 하위 패키지, Repository,
  JPA entity를 직접 import하지 않는다. JPA entity, Redis/JWT/Spring Web 타입은 공개 계약에 두지
  않는다.
- 자동으로 강제되는 규칙은 `architecture` 태그가 붙은 여섯 클래스가 원본이다 — `ModularityTests`, `ArchitectureRulesTest`,
  `AggregateAssociationTest`(`com.ticket`)와 `SharedModulePurityTest`, `ExceptionHandlerScopeTest`, `ErrorCodeUniquenessTest`(`com.ticket.shared` 아래).
  테스트에 없는 규칙도 자동으로 폐기하지 않는다.

## Bounded Context

| BC | 소유 | 비고 |
| --- | --- | --- |
| Show | Show, ShowGenre, Category, Genre, Performer, Performance(회차 일정만), Grade, PerformanceGrade | 가격 원본은 `PerformanceGrade.price`. Show의 판매 필드(`displaySaleType`/`displaySaleWindow`)는 화면 표시 전용이고 실제 판단은 Booking의 `PerformanceSalesPolicy`가 한다 |
| Venue | Venue, Seat, Region | 물리 시설. 좌석은 회차와 무관하게 존재한다 |
| Booking | PerformanceSeat, Selection, Hold, Order, OrderSeat, Ticket, PerformanceSalesPolicy | 좌석 선점·주문과 발권 모델을 소유한다. admission token 검증도 소유한다 |
| Payment | Payment | 결제 시도와 PG(토스페이먼츠) 승인·취소. 승인된 결제를 booking 공개 계약으로 주문 확정에 잇는다 |
| Like | Like | 찜 데이터·불변식. 대상 종류는 `LikeType`으로 값화(지금은 SHOW뿐). 찜 생성·해제·상태 조회 endpoint는 like가 소유하고, 공연 표시값을 조합하는 "내 찜 목록"만 show가 소유한다 |
| Member | Member, MemberSocialAccount | 회원 테이블과 인증 데이터(이메일·역할·탈퇴 상태·소셜 연결). 가입·로그인은 소셜(OAuth2) 전용이라 소셜 신원 해석(없으면 회원 생성)과 활성 상태 확인을 member의 공개 계약이 맡고, 코드 교환·갱신·로그아웃·탈퇴 조립과 JWT·OAuth2 provider 처리는 `security`가 소유한다 |

## Context Dependencies

**의존 관계 목록은 여기 복제하지 않는다.** 승인된 edge는 `ModularityTests.APPROVED_DEPENDENCY_DAG`,
지금 실제 구조는 `DocumentationTests`가 `build/spring-modulith-docs`에 만드는 도표(로컬 `./gradlew test`로 만든다. CI는
산출물로 올리지 않는다)가 원본이다. 아래는 **왜 그 edge가 허용되는가**만 적는다.

- `shared`는 `@Modulith(sharedModules = "shared")`로 선언하고 어떤 모듈도 참조하지 않는 leaf다.
- `security -> member`는 OAuth2 로그인·코드 교환·토큰 재발급에서 member의 공개 계약으로 소셜 신원을
  회원으로 해석하고 현재 활성 상태를 확인하기 위한 단방향 의존이다. 요청마다 도는 access token
  인증은 토큰의 서명·만료만 보고 member를 조회하지 않는다. security는 인증 흐름과 전역 API URL 접근
  정책·401/403 변환과 요청 주체를 `AuthenticatedMember`로 두는 인증 필터를 소유하고(controller는
  `@AuthenticationPrincipal`로 받는다), member는 security를 참조하지 않는다.
- 탈퇴 회원의 access token은 만료 전까지 인증을 통과한다. 그 사이 막아야 하는 것은 좌석을 실제로
  점유하는 주문 생성뿐이라, booking의 주문 쓰기 트랜잭션(`PendingOrderCreator`)이 좌석 임대 전에
  `MemberLookupApi.requireActive`로 확인한다(2026-11-20 D6). 조회·좌석 선택·찜 연산은 확인하지 않는다.
- booking은 그 밖에 주문 상세(`GetOrderDetailUseCase`)에서 `MemberLookupApi.getProfile`로 주문자 이름·이메일을
  읽는다. 탈퇴했거나 없는 회원이면 404(E404)라 탈퇴 회원의 주문은 본인에게도 보이지 않는다.
- `show -> member`, `like -> member`는 controller가 인증된 회원을 `member.api`의 `AuthenticatedMember`로 받기
  때문이다(booking의 controller도 같다). 두 모듈은 회원을 조회하지 않는다.
- `show -> venue`는 표시값 조립, `show -> like`는 공연 상세의 찜 개수와 "내 찜 목록" 조회 위임 때문이다.
- `booking -> show`는 있지만 `booking -> venue`는 없다. booking이 쓰는
  `PerformanceSaleInfoApi`/`PerformanceLayoutApi`/`PerformanceSummaryApi`를 show가 façade로 유지하기
  때문이다.
- `booking -> security`는 WebSocket 인증 하나뿐이다. STOMP CONNECT는 HTTP filter chain을 타지 않아
  좌석 상태 구독 인터셉터가 access token을 직접 검증한다.
- `payment -> booking`은 결제 확정 하나다. payment가 booking의 `OrderPaymentApi`로 주문 금액을 읽고, 같은 트랜잭션에서 주문과
  좌석을 확정한다([ADR 0025](adr/0025-payment-confirms-order-in-one-transaction-pg-call-outside.md)). booking은 payment를 모른다.
  `payment -> member`는 controller가 `AuthenticatedMember`를 받기 때문이다.
- 순환은 없다. 새 edge가 필요해 보이면 먼저 반대 방향으로 풀 수 있는지 본다.

## Aggregates

| Aggregate root | 함께 사는 것 | BC |
| --- | --- | --- |
| Venue | — | Venue |
| Seat | — | Venue |
| Show | ShowGenre(Show↔Genre 연결 entity) | Show |
| Performance | PerformanceGrade | Show |
| Grade / Category / Genre / Performer | — | Show |
| PerformanceSalesPolicy | BookingWindow · HoldPolicy · QueuePolicy(값 객체) | Booking |
| PerformanceSeat | — | Booking |
| Order | OrderSeat | Booking |
| Ticket | — | Booking |
| Payment | — | Payment |
| Like | — | Like |
| Member | MemberSocialAccount | Member |

**Hold와 Selection은 DB aggregate가 아니다.** 둘 다 Redis에만 있는 짧은 수명 상태다. 선점 기록은
DB에 따로 남기지 않는다. 주문의 `holdKey`가 선점 한 건을 가리킨다(`hold_history`는 쓰지 않음, [용어집](glossary.md)).

## Aggregate Rules

나누는 기준은 두 가지다.

- **자식이 부모 없이 존재할 수 없으면 같은 aggregate다.** OrderSeat는 Order 없이, MemberSocialAccount는
  Member 없이, PerformanceGrade는 Performance 없이 의미가 없다.
- **수가 많거나 독립적으로 경합하면 분리한다.** Venue와 Seat, Performance와 PerformanceSeat가 그
  예다. 좌석 한 자리를 파는 데 회차 전체가 잠기지 않도록 PerformanceSeat는 독립 Aggregate다.

**aggregate 사이는 식별자로 참조한다.** 다른 aggregate를 객체로 붙잡고 있으면 한 트랜잭션에서 둘을
같이 고치는 코드가 쉽게 써지기 때문이다.

| 경계 | 참조 | Repository |
| --- | --- | --- |
| 같은 Aggregate 내부 | Entity 연관관계 가능(`@ManyToOne(LAZY, optional=false)`) | Root만 Repository |
| 같은 BC, 다른 Aggregate | scalar ID 참조. read model에서는 JOIN 가능 | 각 Root별 Repository |
| 다른 BC | scalar ID 참조(강제). 상대 모듈이 공개한 query API를 쓴다 | 각 BC가 자기 Repository 소유 |
| cross-BC DB JOIN | reporting/integration read model처럼 명시적으로 허용된 경우만. 현재 애플리케이션 안에는 예외가 없다 | — |

Querydsl `Q`-type이 각 BC의 `<bc>.domain`에 생성되므로 다른 BC의 `Q`-type을 import하면 구조 테스트가
잡는다. 여러 모듈의 테이블을 raw SQL로 함께 채우는 유일한 코드는 초기 데이터 적재이고, 그것은
애플리케이션이 아니라 저장소 최상위 `seed/`의 독립 실행 프로그램이라 `bootJar`에 들어가지 않고 module
탐지 대상도 아니다.

부모 쪽 `@OneToMany` 컬렉션은 자식 수가 적고 lifecycle이 완전히 묶일 때만 둔다 — `Venue`→`Seat`,
`Performance`→`PerformanceSeat`처럼 자식이 수천 개인 관계는 컬렉션으로 두지 않는다. soft delete를
쓰는 자식(`Member`→`MemberSocialAccount`)에는 `orphanRemoval`을 붙이지 않는다. 자식 조건으로
root를 찾는 조회는 root Repository가 가진다(`MemberRepository.findActiveBySocialAccount`).

**객체 참조를 scalar로 바꿀 때 주의**: Spring Data 파생 쿼리가 런타임에 깨진다.
`findAllByCategory_CodeOrderByName`처럼 메서드 이름이 연관관계 경로를 타면 컴파일은 통과하고
컨텍스트 로딩 시점에 `PropertyReferenceException`이 난다. 명시적 join JPQL(`@Query`)로 바꾼다.

가격은 세 시점의 스냅샷 체인이다: `PerformanceGrade.price`(운영자 구성. 판매 오픈 전에만 바꿀 수 있다는
정책은 아직 코드에서 강제되지 않는다: [#269](https://github.com/ticket-project/ticket-core/issues/269)) →
`PerformanceSeat.unitPrice`(판매 좌석 생성 시 snapshot, 오픈 후 불변) → `OrderSeat.unitPrice`(주문
생성 시 snapshot, 생성 후 불변). booking은 이 조립에 show의 공개 계약만 쓰고 show entity를 JPA로
참조하지 않는다.

**Like 조합 규칙**: 찜의 데이터·불변식은 `like`가 소유한다. **다른 BC의 예/아니오(존재)만 있으면 되는
것**(찜하기·찜 해제·찜 상태 조회)은 like가 소유하고, **다른 BC의 실제 표시 데이터**가 필요한 것("내 찜
목록"의 공연 제목·이미지·공연장 이름)은 그 데이터를 가진 show가 소유한다. `show.domain`은 like를
모른다 — `show.usecase`의 조회 use case가 like의 공개 조회 API(`LikeQueryApi`)를 주입받아
조합한다(직접 데이터 JOIN 아님). 반대로 like는 존재 확인을 하지 않는다 — 존재하지 않는 대상을 찜해도
막지 않는다. 회원 활성 상태도 확인하지 않는다 — 탈퇴 회원의 남은 토큰으로 생긴 찜은 막을 가치가 작다.

## Module Structure

물리적으로 별도 Gradle 모듈이 아니라 `<module>` 아래 패키지다. 작은/중간 업무 모듈은 `<module>.<role>`,
큰 `booking`은 `<module>.<capability>.<role>`로 둔다. `booking`의 capability 하위 패키지는 별도 Application Module이
아니다. `security`는 `auth`/`jwt`/
`oauth`/`token`/`http` 등 기능별로, `shared`는 공개 계약 `api`/`web`/`exception`/`jpa`와 실행 설정 `config`로
나눈다. `booking`에는 capability 외에 기술 패키지 `admission`(admission token 검증·예매 진입 확인),
`websocket`(STOMP 설정·인증·좌석 상태 relay 구독)이 있다. `payment`에는 `port.PaymentGateway`의 토스페이먼츠 구현인 기술 패키지
`toss`가 있다. 좌석 상태 변경은 락 없이 `persistence`의 Lua 스크립트가
한다([예매 수명주기](core-booking-lifecycle.md#지켜야-할-원칙)). 쓰지 않는 역할 폴더를 미리 만들지 않는다.

| 역할 | 책임 |
| --- | --- |
| `api` | 다른 모듈에 공개하는 계약과 snapshot. 구현 빈은 두지 않는다 |
| `endpoint` | HTTP Controller, 입력·응답 계약, API 문서화 |
| `usecase` | 요청 조립, 조회 파라미터·최종 응답, 트랜잭션 경계 |
| `domain` | 상태·업무 규칙·Aggregate 저장 계약 |
| `persistence` | Spring Data가 구현하지 않는 저장 구현(Redis 등)과 자기 모듈 DB 조회 구현(`*QuerydslRepository`) |
| `port` | 발행·외부 provider 등 출력 계약 |
| `event` | booking의 커밋 후 후속 처리 조율 |
| `exception` | 모듈 오류 코드·예외·처리기 |

Repository는 Aggregate 저장·복원 계약이므로 `domain`이 소유한다. JPA로 끝나는 `domain`의 `*Repository`는
Spring Data `Repository<T, ID>`를 확장해 **Spring Data가 직접 구현한다** — 별도 adapter나 `SpringData*`
인터페이스를 두지 않는다. `@Query`·`@Lock` 같은 JPA 표기는 그 인터페이스 메서드에 두고, 상태 고정 인자·빈
입력 guard·map 변환 같은 작은 조립은 `default` 메서드로 둔다. Redis처럼 Spring Data가 구현하지 않는 계약의
구현만 `persistence`에 둔다. 자기 모듈 화면 조회는 `persistence`의 구체 조회 Repository(`*QuerydslRepository`)가
담당하며, `usecase`가 검색 조건·커서·결과 타입을 소유한다. use case는 자기 모듈 조회 Repository와 `domain`
Repository를 부를 수 있지만 그 밖의 `persistence` 구현(Redis 등)은 직접 부르지 않는다. 다른 모듈의 데이터
조합은 use case가 공개 API를 통해 한다.

Redis key 조립과 물리 TTL은 소유 모듈의 `persistence` 구현이 맡고 `usecase`·`domain`은 저장 기술 중립
계약을 사용한다. 역할 패키지가 아닌 곳에서 조립하는 key도 있다 — refresh token·OAuth2 인증 코드 key는 security의
`token.RedisRefreshTokenStore`·`oauth.RedisOAuth2AuthCodeStore`가 조립한다. 여러 capability를
조율하는 코드는 결과를 책임지는 곳에 둔다. `common`/`util`/`helper` 같은 소유권 없는 패키지는 만들지
않는다.

로컬 캐시(Caffeine)는 캐시 이름을 `shared.api.CacheNames`에, 캐시별 유지 시간·상한을 `shared.config.CacheConfig`에
한 벌씩 두고, `@Cacheable`은 값을 소유한 모듈의 bean에 붙인다. 캐시별 유지 시간과 반영 지연은 [운영](operations.md#core-용량-관측)의
캐시 표가 원본이다. 판정 경로의 좌석 상태·회원·진행 중 주문은 캐시하지 않는다.

### HTTP와 공개 계약

`domain`·`usecase`·`port`·module `api`는 Spring Web/Swagger에 의존하지 않는다. Jackson은 그 제한에서
빠져 있어 일부 use case 중첩 record에 `@JsonProperty`가 있다. 응답 DTO는 따로
분리하지 않기로 했다([#249](https://github.com/ticket-project/ticket-core/issues/249)).
모듈 밖으로는 엔티티를 노출하지 않고 snapshot 값으로 내보낸다.

### 프론트엔드 호환

ticket-fe는 지금 고칠 수 없다(사용자 결정 2026-11-09). FE가 쓰는 계약을 지키면서 바꾼다.

- FE가 부르는 HTTP API와 STOMP 주소의 경로, 요청·응답 형식, 오류 코드는 그대로 둔다.
- 동작이나 형식을 바꿔야 하면 새 경로(새 API, 새 STOMP 주소)를 추가하고, 측정 시나리오(`gatling-test`)는 새 경로를 쓴다.
- 옛 경로는 FE가 새 경로로 옮긴 뒤 지운다. FE가 부르지 않는 경로(예: gatling만 쓰는 `GET /api/v1/performances/{performanceId}/seats/occupancy`)는 이 규칙 밖이다.
- 예외: 좌석 알림 `/topic/performance/{performanceId}/seats`는 2026-11-09 배포(PR #304)에서 묶음 형식으로 바뀌어 FE가 읽지 못해 옛 형식으로 되살렸고, 묶음은 새 주소 `.../seats/batch`로 옮겼다. 두 주소의 형식과 구독 검사는 [예매 수명주기](core-booking-lifecycle.md#좌석-선택과-해제-알림-순서)가 원본이다.

FE가 부르는 경로는 아래와 같다(ticket-fe `origin/dev`·`main` 2026-05-29 기준 `src/features/*/api`와 `seatSocketClient.ts`, 바뀌었으면 ticket-fe 코드가 원본).

| 영역 | 경로 |
| --- | --- |
| 인증 | `/api/v1/auth/logout`, `/api/v1/auth/oauth2/token`, `/api/v1/auth/refresh`, `/api/v1/auth/social/urls` |
| 회원·좋아요 | `/api/v1/members`, `/api/v1/members/me/likes`, `/api/v1/likes/shows/{showId}` |
| 공연 | `/api/v1/genres`, `/api/v1/shows`, `/api/v1/shows/latest`, `/api/v1/shows/sale-opening-soon`, `/api/v1/shows/sale-opening-soon/page`, `/api/v1/shows/{showId}`, `/api/v1/shows/{showId}/seats`, `/api/v1/shows/{showId}/venue-layout` |
| 회차·좌석 | `/api/v1/performances/{performanceId}/summary`, `.../seats/availability`, `.../seats/status`, `.../seats/{seatId}/select`(POST·DELETE), `.../seats/select`(DELETE) |
| 주문 | `/api/v1/orders`, `/api/v1/orders/{orderKey}` |
| WebSocket | SockJS `/ws`, 구독 `/topic/performance/{performanceId}/seats`(구독 때 admission token 헤더를 보내지 않는다) |

### 오류 처리

모듈별 `*ErrorCode`와 예외가 업무 오류를 표현하고 예외는 HTTP 상태를 모른다 — HTTP 상태는 모듈의
handler가 오류 코드 enum의 exhaustive switch로 정한다. 업무 예외는 `<Module>Exception(<Module>ErrorCode[, data])`
하나가 기본이고 공개 문구는 오류 코드 enum이 갖는다([ADR 0010](adr/0010-exceptions-do-not-own-http-status.md)).
booking은 이와 별도로 admission token 오류 `AdmissionTokenException(AdmissionErrorCode, reason)`을 두고,
security의 예외는 `java.lang.SecurityException`을 가리지 않도록 `AuthException(SecurityErrorCode[, data])`이다. venue에는 오류 코드 체계가 없다 — 공통 `NotFoundException` 하위 타입(`VenueNotFoundException`)만 있다. payment는
`PaymentException(PaymentErrorCode[, data])`(E9xxx)이다. 어느 모듈의 것도 아닌 오류와 base 타입은 `shared.exception`이 소유한다.
