# 과잉 설계 감사 3차 (2026-11-18)

master `0920be82` 기준. 1차(10-26)·2차(11-09)에 이어 ticket-core 전체(main 13,944줄, test 20,500줄, 빌드·seed·ops·문서)를
7구역으로 나눠 읽었다. 코드는 바꾸지 않았고 테스트도 돌리지 않았다. 줄 수는 읽고 센 추정이다.

- 표의 **확인** 열: ✔는 감사 에이전트 보고를 Claude가 원문·grep으로 다시 대조한 항목, 빈칸은 에이전트 보고만 있는 항목이다.
  지난 감사에서 에이전트 추정의 약 25%가 틀렸으므로 빈칸 항목은 적용 전에 다시 본다.
- "FE가 부르지 않는다"의 근거는 로컬 `ticket-fe` 체크아웃(`dev` `25ab6d6`, 2026-03-31)이다. 운영 FE와 같은 버전인지는 확인하지 않았다.
- 철회 목록(todo "과잉 설계 감사(2026-11-09)에서 남은 결정")에 있는 항목은 다시 넣지 않았다.

## 적용 결과(2026-11-19)

C·D·E를 구역 4개(booking·payment, show·venue·like, security·member·shared·설정, 빌드·ops·문서·공통 테스트)로 나눠 적용했다.
옛 Core EC2를 종료해 E2도 적용했다. A·B·F는 하지 않았다.

보고서와 다르게 한 것:

- **E3**: starter만 지우면 운영 classpath에서 `spring-modulith-runtime`(모듈별 Flyway 실행기 포함)이 빠진다. 테스트는
  starter-test가 같은 jar를 가져와 이 회귀를 못 잡는다. runtime을 직접 선언해 남겼다.
- **C19**: Origin·Referer가 없을 때 돌아갈 FE 주소는 요청 호스트가 localhost·127.0.0.1이면 로컬, 아니면 운영으로 정한다
  (프로파일별 기본 URI 설정을 지운 대신). 로컬을 LAN IP로 부르고 Origin도 없을 때만 예전과 다르다.
- **C15**: 회차 배치도의 등급 이름·코드가 회차 표시값 10분 캐시 값이 된다(재조회 제거의 대가).
- **C12 중 찾은 기존 버그**: 판매 표시 기간 두 열이 모두 NULL인 공연을 읽으면 Hibernate가 `@Embedded`를 null로 읽어 NPE가
  났다(master의 공연 상세도 같은 경로). 빈 창(CLOSED)으로 보게 고쳤다.
- **C9**: 문자열 `performanceId` claim은 이제 거부한다(ticket-queue 이력에 문자열 발급 없음).
- 건너뜀: C10·`releaseIfOwned`의 `@Nullable`(`CoreRedisIntegrationTest`와 함께 — todo), C6 catch 정리(지금이 읽기 쉬움),
  C11 `@Version`(이슈 #219), C16 `Category.name`(DB NOT NULL이라 fixture가 깨짐), C25 `getOrCreateMember` private(테스트가
  연결 정책을 이 메서드로 봄), D6의 롤백 테스트, 계약 테스트 8곳 MockMvc 공통화(구역을 넘음), E5 runbook 2·4단계(ECS 점검
  계정·todo 링크가 씀).
- 더한 것: D19를 위해 `ArchitectureRulesTest`에 `@ArchTag`를 붙여 `architectureTest`가 16건에서 28건이 됐다.

## 한눈에

| 묶음 | 무엇 | main | test | 기타 |
| --- | --- | --- | --- | --- |
| A. 계약·제품 결정 | 아무도 부르지 않는 공개 API·필드 삭제 | 약 -800 | 약 -1,000 | |
| B. ADR 의도 확인 | ADR이 일부러 둔 구조 | 약 -100 ~ -450 | 약 -50 ~ -450 | |
| C. 바로 적용 가능 | 계약·ADR 무관, 확신 높음·중간 | 약 -650 | 약 -150 | |
| D. 테스트 정리 | 중복·복붙·프레임워크 동작 검증 | | 약 -1,900 | |
| E. 빌드·ops·문서 | 백업 폴더·옛 배포 job·잡설정 | | | 약 -8,300줄, 의존성 -1 |
| F. 운영 확인이 먼저 | 운영 데이터·state·외부 호출을 봐야 정해지는 것 | 약 -10 | 약 -10 | migration 1 |

전부 적용하면 main 약 -1,500(11%), test 약 -3,000(15%), 의존성 -1. 추천 순서는 C → D → E(백업 폴더) → A의 결정 → B.

## A. 계약·제품 결정이 필요한 것

호출자 0은 ticket-fe `src`, ticket-queue, gatling-test를 grep한 결과다. 지우면 공개 HTTP 계약이 줄어든다.

| # | 무엇 | 위치 | 근거 | main/test | 확인 | 확신 |
| --- | --- | --- | --- | --- | --- | --- |
| A1 | 공연 검색 API 2개 `GET /api/v1/shows/search`, `/search/count` | `show/endpoint/ShowController.java:155-197`, `SearchShowsUseCase`, `CountSearchShowsUseCase`, `ShowSearchCriteria`, `ShowSearchRequest`, `ShowQuerydslRepository.java:89-106,145-169,221-240` | FE 검색 화면은 "준비 중" 한 줄, 헤더 검색창 주석 처리. Core 안에서도 컨트롤러·계약 테스트만 참조 | -310 / -420 | ✔ | 높음(사실), 결정은 제품 |
| A2 | 점유 좌석 목록 API `/seats/occupied` | `seat/usecase/GetOccupiedSeatsUseCase`, `OccupiedSeatsReader`, `PerformanceSeatQueryController.java:77-92`, `CacheConfig`의 OCCUPIED 캐시 | 1비트 새 API `/seats/occupancy`가 대체. `docs/plans/core-cpu-per-user.md` 2-1이 "같은 빌드로 전후를 잰 뒤 지운다"로 이미 정함. gatling은 `-DseatStatusSource=occupied`일 때만 사용 | -125 / -230 | ✔ | 높음(전후 측정 완료가 조건) |
| A3 | 회차 진입 방식 API `/booking/performances/{id}/booking-mode` | `salespolicy/endpoint/PerformanceEntryModeController`, `GetPerformanceEntryModeUseCase`, `ApiSecurityConfig.java:69` | 호출 0. 지우면 `BookingWindowStatus`·`statusAt`도 `if` 두 줄로 줄어 -20 더. ADR 0006은 "배포된 endpoint"라고 사실만 적음 | -113 / -210 | ✔ | 중간 |
| A4 | 오픈 예정 목록의 필터 5개(`title`, `saleStartDateFrom/To`, `saleEndDateFrom/To`) | `SaleOpeningSoonRequest.java:24,31-41`, `SaleOpeningSoonSearchParam`(40줄), `ShowQuerydslRepository.java:132-141` | FE는 `category, region, cursor, size, sort`만 보냄. 홈 요약은 `null` 7개로 부름. 모르는 파라미터는 Spring이 무시하므로 400이 나지 않음 | -60 / -100 | ✔ | 높음 |
| A5 | 공연 상세 `priceSummary` | `ShowQuerydslRepository.java:517-537`, `GetShowDetailUseCase.java:82,105-112,137` | FE 타입에 없고 grep 0. 상세마다 집계 쿼리 1번이 사라짐. ADR 0005 2절이 "필요하면 파생"이라 조건부 | -32 / -65 | ✔ | 중간 |
| A6 | DESELECTED 알림의 `performanceSeatId` 조회 3곳 | `DeselectSeatUseCase.java:54-60`, `DeselectAllSeatsUseCase.java:47-49,65-71`, `NotifyExpiredSelectionsUseCase.java:70-72,81-87` | 알림 한 칸을 채우려 DB를 읽음. FE `seatSocketClient.ts`는 이 필드를 안 읽음(grep 0). 필드는 남기고 값만 null. todo B3(조회 실패 시 알림 100건 유실)도 함께 사라짐 | -45 / -30 | ✔ | 중간 |
| A7 | 회차 배치도 API `/performances/{id}/seat-map` | `PerformanceSeatQueryController.java:47-53`, `GetPerformanceSeatMapUseCase`, `GetShowSeatMapUseCase`의 변환 | 호출 0. 지우면 use case 둘이 하나로 합쳐짐. **ADR 0005가 "seat-map은 그대로 유지"라고 명시** — 정식 계약을 지우고 호환용을 남기는 방향이라 추천하지 않음 | -100 / -100 | ✔ | 낮음 |
| A8 | 목록 카드 응답 record 5벌 합치기 | `GetShowsUseCase.java:45-92` 외 4곳 | 필드가 서로의 부분집합. 합치면 응답에 필드가 늘어남(15,000석 배치도 합치기를 철회한 것과 같은 종류) | -60 / 0 | | 낮음 |

## B. ADR 의도를 먼저 확인할 것

| # | 무엇 | 위치 | ADR | main/test | 확인 | 추천 |
| --- | --- | --- | --- | --- | --- | --- |
| B1 | Payment 모듈·Ticket 엔티티 | `payment/**`(207줄), `booking/ticket/**`(147줄) | 0005 "entity-only 단계" | a: Repository 2개만 -43 / 0, b: +상태 전이 -95 / -150, c: 전부 -354 / -445 | ✔ (Repository 사용처 0) | a. c는 철회된 `*SlicingSchemaTest` 삭제와 겹침 |
| B2 | `NotFoundException` 하위 타입 4종(`Show`, `Performance`, `Venue`, `Member`) | `show/exception`, `venue/exception`, `member/exception/MemberNotFoundException` | 0010 갱신 "하위 타입은 그대로" | -60 / 타입 단정 수정 | ✔ (타입별 catch 0, 부모 catch 2곳뿐) | 유지 또는 `Venue`만 |
| B3 | `SocialAccountUnlinker` 인터페이스 | `security/oauth/SocialAccountUnlinker.java` | 0012 갱신 "port는 그대로" | -8 / 0 | ✔ (구현 1개) | 유지 |
| B4 | yml의 기본값 중 ADR이 운영 정책으로 인용한 3개 | `application.yml:32,34`, `EventPublicationMaintenance.java:37` | 0003 | -4 | | 유지 |
| B5 | `BookingErrorCode.E6003` | `BookingErrorCode.java:29` | 0022, gatling 판정이 문자열 사용, todo "수용량 판정의 과부하 신호" | -2 / -5 | ✔ (main에서 던지는 곳 0) | todo 항목과 같이 정함 |
| B6 | member 오류 코드 1개짜리 예외·enum·handler | `member/exception/**` | 0002·0010 | -50 | | 추천 안 함 |

## C. 바로 적용할 수 있는 것

계약·ADR을 건드리지 않는다. 동작이 바뀌는 것은 "위험" 열에 적었다.

### C-1. 주문·결제

| # | 무엇 | 위치 | 대체 | main/test | 위험 | 확인 |
| --- | --- | --- | --- | --- | --- | --- |
| C1 | `OrderTerminationService` 계층 | `order/usecase/OrderTerminationService.java`(67줄) | `cancel` 3줄은 `CancelOrderUseCase`로, `expireAll`은 `ExpireOrderUseCase` private 메서드로. 11/18 만료가 `OrdersExpired`로 갈라져 두 메서드가 공유하는 코드가 없음 | -30 / -30 | 없음 | ✔ |
| C2 | 만료 조회 1건용·N건용 두 벌 | `OrderRepository.java:67-81` | `findExpirableForUpdateSkipLocked(now, after, 1).stream().findFirst()` | -11 / 이름만 9곳 | SQL 동일 여부는 통합 테스트로 확인 | ✔ |
| C3 | `pendingOrderErrorIfStarted`의 던지고-잡고-코드 비교 | `CreateOrderUseCase.java:104-109,176-184` | `NOT_SELECTED` 분기 안에서 진행 중 주문을 먼저 확인 | -10 / 0 | 실패 경로의 조회 순서만 바뀜(E5004면 Redis 조회 생략) | ✔ |
| C4 | 취소 후처리 단건 조회 경로·스냅숏 Map | `OrderHoldSnapshot`, `OrderHoldSnapshotReader.java:27-30`, `BookingEventListeners.java:66-74,101-113` | `readAll(List.of(id))`, 스냅숏은 `List<Seat(performanceSeatId, seatId)>` | -20 / 수정 | debug 로그 1개 사라짐 | ✔ |
| C5 | `OrderRemainingTime` 유틸 | `order/domain/OrderRemainingTime.java` | `Order.remainingSeconds(now)`, 생성 경로는 `Duration.between` 한 줄(PENDING 분기 죽어 있음) | -10 / -30 | 없음 | ✔ |
| C6 | 작은 것 | `OrderRepository.java:33-42`(`@Query` → 파생 쿼리+`@Lock`), `:51-59`(`join fetch` → `@EntityGraph`), `:61-63` default 래퍼, `PendingOrderCreator.generateOrderKey`, `Order.addOrderSeat` 반환값, `orphanRemoval` | | 약 -25 | `@EntityGraph`는 inner→left join | |

### C-2. 좌석·선택·선점

| # | 무엇 | 위치 | 대체 | main/test | 위험 | 확인 |
| --- | --- | --- | --- | --- | --- | --- |
| C7 | `SeatSelectionService` 중간 계층 | `selection/domain/SeatSelectionService.java`(108줄) | 메서드마다 main 호출자 1곳. 선점 쪽처럼 use case에서 `switch`. 보수안은 로그·`logNotOwned`·안 쓰는 boolean만 지우기(-20) | -85 / -50 | `CreateOrderUseCase`가 길어짐. todo "계층 폴더"에서 이 클래스 빠짐 | ✔ (호출자) |
| C8 | `SeatAvailabilitySnapshotReader` | `seat/usecase/SeatAvailabilitySnapshotReader.java` | 호출자 1곳, 하는 일은 두 읽기를 트랜잭션 하나로 묶기. 정책은 1초 캐시라 묶을 이득 없음 | -28 / 0 | 저장소 메서드에 `@Transactional`을 붙이는 첫 선례 | ✔ (호출자) |
| C9 | `readLongClaim` 문자열 분기 | `admission/JwtAdmissionVerifier.java:72,139-153` | `instanceof Number n` 한 번. ticket-queue는 숫자로만 발급 | -9 / 0 | 옛 queue가 문자열로 발급한 적 있는지 미확인 | |
| C10 | `memberKeyOf` | `SeatSelectionService.java:95-98`, `SeatSelectionStore` | 저장소가 `Long memberId`를 받고 안에서 `toString()`. 선점 저장소는 이미 그렇게 함 | -8 / 수정 30곳 | 없음 | ✔ |
| C11 | 작은 것 | `WebSocketAuthInterceptor.java:45` `@Order`(직접 등록이라 효과 없음), `SeatStatusRelay.java:97-99` → `LinkedHashMap.putLast`, `GetShowSeatMapUseCase.Input` → `requirePositiveId`, `releaseIfOwned`의 테스트 전용 null 분기, 엔티티 2개의 쓰이지 않는 `@Version`, `NotifyExpiredSelectionsUseCase`의 `Math.max`, `PerformanceSeatIdsReader`의 버리는 state | | 약 -25 | `@Version`은 이슈 #219와 함께 판단 | ✔ (`@Order`, `putLast`) |

### C-3. show·venue·like

| # | 무엇 | 위치 | 대체 | main/test | 위험 | 확인 |
| --- | --- | --- | --- | --- | --- | --- |
| C12 | 장르 3중 조인+GROUP BY+2단계 조회 | `ShowQuerydslRepository.java:443-513` | EXISTS 서브쿼리 하나(카테고리·장르를 같은 EXISTS에). todo M16 | -45 / 수정 | 쿼리 수·정렬을 테스트로 대조, 실행 계획 미확인 | |
| C13 | 찜 커서 페이지 손 계산 | `like/domain/LikeRepository.java:36-64`, `LikeQueryService.java:31-35` | `Slice` 파생 쿼리 + 첫 페이지는 `Long.MAX_VALUE` | -28 / 0 | `size` 오류 문구가 Spring 문구로 바뀌는지 미확인 | ✔ |
| C14 | `ShowVenueLayoutReader` 위임 | `show/usecase/ShowVenueLayoutReader.java` | use case에 `@Cacheable(sync=true)`, 클래스 `@Transactional` 제거 | -22 / 대상만 | P-022(캐시 대기 교착) 재현 안 되는지 확인 | |
| C15 | seat-map 배치 조회가 캐시된 표시값을 다시 읽음 | `PerformanceSnapshotService.java:66-87,98-128` | `PerformanceSaleHeaderReader.read()` 재사용 | -20 / 수정 | A7을 하면 사라짐 | |
| C16 | 작은 것 | 장르 이름 묶기 → inner join+`groupingBy`(-9), 회차 요약 `Output`=`PerformanceSummarySnapshot`(-8), `PerformanceGrade.validatePrice`(prod 호출 0, DB CHECK 있음, -8), 공개 snapshot의 읽히지 않는 필드 8개(-12), `Category.name`, 빈 compact 생성자, `@AllArgsConstructor` 2개, `venue.regionCode()` 재사용, `Set.copyOf(...toList())` 6곳, `SliceResponse.of` 3벌 | | 약 -60 | snapshot 필드는 테스트 수정이 이득보다 클 수 있음 | |

### C-4. security·member·shared·설정

| # | 무엇 | 위치 | 대체 | main/test | 위험 | 확인 |
| --- | --- | --- | --- | --- | --- | --- |
| C17 | `CacheConfig` 상수 15개·이름 목록 두 번 | `shared/config/CacheConfig.java:30-117` | `setCacheNames(List.of())`로 정적 모드만 켜고 `register(manager, 이름, ttl, 상한)` 8줄. 순서 함정 주석도 사라짐 | -45 / 0 | 없음. `CacheConfigTest`가 값 8종을 그대로 검증 | ✔ (구조) |
| C18 | 액세스 토큰 필터 묶음 | `AccessTokenAuthenticationFilter.java:30-84`, `AccessTokenFailure.java`(18줄), `RestAuthenticationEntryPoint.java:35-46` | 상수 하나는 필터로, `IllegalArgumentException` 흐름 제어 제거, 401 응답기가 예외를 만들었다 다시 꺼내는 것 제거 | -45 / -15 | `clearContext`를 지우면 비우는 주체가 `SecurityContextHolderFilter`로 바뀜(시점 같음) | ✔ (`AccessTokenFailure` 사용처 2) |
| C19 | OAuth 리다이렉트 설정 6개 → 2개 | `OAuth2FrontendRedirectResolver.java`, yml 3개 | 경로는 둘 다 `/auth/callback`, 경로 env는 어디서도 안 줌. **todo에 있음** — 미뤄 둔 이유("운영 .env 확인")는 ECS 태스크 정의가 저장소에 있어 해소. 옛 EC2 `.env`만 미확인 | -35, yml -8 / -6 | 리다이렉트 값 동일 | ✔ (env 0건) |
| C20 | yml의 기본값 재기재 약 10개 | `application.yml:28,80-81,107-110,69-70`, `application-*.yml:6,16-20`, `JwtProperties.issuer` 중복, test yml p6spy 4줄 | 삭제(B4의 ADR 0003 인용 3개는 제외) | yml -18 / -4 | `FlywayConfigurationTest` 수정. p6spy는 루트 `spy.log`(9/29) 때문에 실제 동작 미확인 | |
| C21 | 암호화 쿠키 저장소 내부 | `EncryptedCookieOAuth2AuthorizationRequestRepository.java:204-215` 등 | `WebUtils.getCookie`, state 검사 중복·오버로드 제거. 저장소 자체는 유지(D2-3) | -18 / 0 | 없음 | |
| C22 | 재발급·코드 교환의 같은 꼬리 | `RefreshAuthTokenUseCase.java:29-35`, `ExchangeOAuth2TokenUseCase.java:37-43` | `findActiveIdentity` Optional + `flatMap` | -12 / ±0 | 모듈 내부 api 변경 | |
| C23 | `IssuedAuthTokens.toString`·고정 `tokenType` | `security/token/IssuedAuthTokens.java` | 가림은 유지, null 분기(죽음)와 늘 "Bearer"인 필드 제거 | -18 / 수정 6곳 | 없음 | |
| C24 | 탈퇴 소셜 해제의 이중 try/catch | `WithdrawCurrentMemberUseCase.java:34-42` | 안쪽 `ProviderSocialAccountUnlinker`가 이미 잡음 → `forEach(unlinker::unlink)` | -8 / -14 | 없음 | ✔ |
| C25 | 작은 것 | `JwtProperties` → record(-10), Security DSL 기본값(`formLogin`·`httpBasic` 끄기, STATELESS가 이미 주는 저장소·requestCache, -5), `/actuator/info`(내용 `{}`, 호출 0, -1/-10), `parseMemberId` 재포장, `id == null ? "unknown"`, 카카오 admin key 기본값 불일치, 빈 userId 검사, `toLowerCase`, `findActiveOrThrow` 인라인, `Content-Type` 두 줄 | | 약 -40 | `/actuator/info`는 공개 표면이 줄어드는 방향 | ✔ (info) |

## D. 테스트 정리

같은 경로·같은 단언을 다른 테스트가 이미 덮는 것, 구현을 베낀 것, 복붙. 안전망(이중 판매·동시성·만료·스키마·다중 인스턴스·보안)은
같은 것을 보는 다른 테스트가 있을 때만 넣었다.

### D-1. booking·payment (62파일 7,875줄, 후보 약 -800)

| # | 무엇 | 위치 | 근거 | 줄 | 확인 | 확신 |
| --- | --- | --- | --- | --- | --- | --- |
| D1 | 서로를 포함하는 테스트·복붙 stub | `CreateOrderUseCaseTest.java:498`(510이 완전 포함), `:278`(172가 인자 전부 verify), `:138`/`:155` 중 하나, `:359`, stub 4곳 | 같은 파일 안 포함 관계 | -80 | ✔ (498) | 높음 |
| D2 | 같은 저장소 조회 테스트 3개·파일 2개 | `PerformanceSeatRepositoryTest.java:78,116,127,111`, `PerformanceSeatRepositorySelectionTest` | 127 = 78 + 116의 합 | -75 | ✔ | 높음 |
| D3 | 예매 진입 검사 분기를 use case 4곳이 반복 | `GetSeatStatusUseCaseTest:151-185`, `SelectSeatUseCaseTest:96,120`, `GetOccupiedSeatsUseCaseTest:122` | 분기는 `BookingEntryGuard` 한 곳. 파일마다 "대기열 필요" 하나는 남김 | -70 | | 중간(의도된 반복인지 결정) |
| D4 | mock 되읽기·50좌석 준비 | `GetPerformanceSeatMapUseCaseTest.java:72-138` | 상태 없는 use case | -60 | | 중간 |
| D5 | `OrderSeatTest` 전체 | `order/domain/OrderSeatTest.java` | Lombok 게터 + "없는 필드" 리플렉션. 값은 `PendingOrderCreatorTest:135-152`가 실제 경로로 봄 | -51 | ✔ | 높음 |
| D6 | 리플렉션 반환 타입·사라진 이벤트 롤백 | `PendingOrderCreationTransactionTest.java:102`(컴파일러가 보장), `:85`(이벤트 없는 경로) | | -47 | | 102 높음, 85 낮음 |
| D7 | 값 하나 만들려고 엔티티 리플렉션 조립 | `BookingEventListenersTest.java:154-192` | snapshot record를 바로 만들면 됨 | -40 | | 높음 |
| D8 | Redis 통합 테스트 준비 복붙 3곳 | `RedissonHoldStoreIntegrationTest:53-86`, `RedissonSeatSelectionStoreIntegrationTest:48-81`, `SeatStatusRelayIntegrationTest:48-68` | 공용 지원 클래스 하나 | -40 | | 중간 |
| D9 | 같은 토큰을 두 번 거부·같은 모양 6개 | `JwtAdmissionVerifierTest.java:189`(164가 포함), `:200`(110과 입력 같음), `:110-162` → `@ParameterizedTest` | | -35 | ✔ (189·200) | 높음 |
| D10 | 그 밖 | 기존 헬퍼 놔두고 `Order` 재조립 4곳(-36), 값 객체·aggregate 같은 규칙(-33), `PendingOrderCreatorTest:94,166`(-29), 계약 테스트 MockMvc 복붙(-27, 8곳 전부면 -70), 정책 fixture 7곳(-20), enum 직렬화만 다른 계약 테스트(-17), 파생 쿼리 성공 경로(-13), stub 네 줄 5번(-12), `RequestedSeatIdsTest:45`(-11), `GetOrderDetailUseCaseTest:84`(-11), `SeatSelectionServiceTest:105`(-11), 좌석 수만 다른 취소(-10), strict stubs 아래 중복 verify(-7), `BookingModuleTests`의 `JPAQueryFactory` mock(todo에 있음) | | 약 -230 | ✔ (`RequestedSeatIds`, `SeatSelectionService:105`) | |

### D-2. 나머지(12,763줄, 후보 약 -1,150)

| # | 무엇 | 위치 | 근거 | 줄 | 확인 | 확신 |
| --- | --- | --- | --- | --- | --- | --- |
| D11 | 컨트롤러 9인자 생성 7번·SecurityContext 4번 | `ShowControllerContractTest.java` | `@BeforeEach` 한 번 | -120 | | 높음 |
| D12 | `persistShow` 7줄 24번·flush/clear 18번 | `ShowQuerydslRepositoryTest.java` | 베이스의 `flushAndClear()`가 이미 있음 | -110 | ✔ | 높음 |
| D13 | 구현을 베낀 Redis 토큰 저장소 mock 테스트 | `RedisRefreshTokenStoreTest`, `RedisOAuth2AuthCodeStoreTest`(129줄) | 보안 테스트라 지우지 않고 실제 Redis 단언 약 25줄로 바꿈(TTL·다른 회원 취소 실패를 새로 봄) | -100 | ✔ (줄 수) | 중간 |
| D14 | `VenueSnapshot` 9인자 14번 | show use case 테스트 9파일 | `ShowFixture.venue(id, name, region)` | -80 | | 높음 |
| D15 | 게터·위임만 보는 테스트 | `ShowTest`(-52), `VenueTest`(-31), `MemberTest:14`, `LikeTest:10`, `PerformanceGradeTest:45` | 같은 값을 실제 경로 테스트가 봄 | -110 | | 중간~높음 |
| D16 | 같은 모양 테스트 묶기 | 커서 거부 7개(-50), `CacheConfigTest` 8개(-45), `DisplaySaleWindowTest` 8개(-40), `ApiSecurityConfigTest` 401 3개(-10), 장르 공백·null(-10) → `@ParameterizedTest` | | -155 | | 높음 |
| D17 | `*SlicingSchemaTest` 4개 뼈대·`persist` 복붙(삭제가 아니라 합치기) | booking·payment·venue | `ModulithFlywayTestSupport`로 | -50 | | 중간 |
| D18 | 같은 헬퍼·규칙을 여러 곳이 반복 | `venueIdsIn` 4곳(-50), `PerformanceSnapshotService*Test` 2파일(-45), `LikeInput` 검증 3곳(-20), `execute(null)` NPE 5곳(-25) | | -140 | | 중간~높음 |
| D19 | `DomainIsolationTest` → `ArchitectureRulesTest` | `DomainIsolationTest.java` | 규칙 하나에 클래스 하나. **todo "architectureTest가 ArchitectureRulesTest를 안 돌린다"를 먼저 고쳐야 함** | -45 | | 중간 |
| D20 | 그 밖 | 인증 계약 테스트의 전체 문자열 비교 뒤 중복 jsonPath(-22), `pollUntil` → Awaitility(-22), 한 테스트만 쓰는 fixture 헬퍼 6개(-20), 어노테이션 하나 보려고 전체 컨텍스트(-20), record를 mock으로(-15), stub 그대로 verify(-15), `ApplicationContextLoadTest` 2개(-14), test yml flyway 위치 중복(-4), 쓰이지 않는 `ModulithFlywayTestSupport.connect`(-7), 쓰이지 않는 `ShowFixture` 3인자 overload(-4) | | 약 -165 | ✔ (`connect`, `pollUntil`) | |

## E. 빌드·ops·문서

| # | 무엇 | 위치 | 근거 | 양 | 확인 | 확신 |
| --- | --- | --- | --- | --- | --- | --- |
| E1 | Datadog 정리 전 백업 폴더 | `ops/datadog/backup-2026-11-12/` | `apply.py`는 `monitors`·`dashboards`만 읽음. 참조는 README 두 줄. 커밋 `b794a7ea`에 그대로 있음 | 30파일 -7,972줄 | ✔ | 높음 |
| E2 | 옛 EC2 배포 job | `.github/workflows/deploy.yml:33-37,103-213` | todo에 있음(옛 서버를 없앨 때) | -116 | ✔ | 높음(시점은 결정) |
| E3 | 모듈 계측 starter | `build.gradle:74`, `libs.versions.toml:26`, `ModulithInsightVerificationTest` | `core-cpu-per-user.md` 2차 후보 4번. 대시보드·알림 30개 어디에도 `module_*` 없음 | 의존성 -1, -66 | ✔ | 높음 |
| E4 | ECS 태스크 정의의 기본값과 같은 env | `ops/ecs/ticket-be.json:99-106,111-114` | `OAUTH2_*_REDIRECT_URI`, `SPRING_DATA_REDIS_PORT`가 yml 기본값과 글자까지 같음 | -12 | ✔ | 높음 |
| E5 | 끝난 절차·계획, 링크 없는 문서 | `ops/datadog/next-start-runbook.md:98-327`(EC2 시절), 좌석 락 재설계 계획(구현됨, 2026-11-19 삭제), `docs/research/postgres-generic-plan-partial-index.md`(링크 0), `ops/datadog/monitors/README.md:51-98`, `docs/ai/README.md:5-14`(AGENTS.md와 같은 목록) | | 최대 -610 | | 중간 |
| E6 | `skills-lock.json` | 루트, `docs/ai/README.md:43` | 읽는 도구 없음, repo-local이라 git이 무결성을 줌. 스킬 고칠 때마다 해시 수작업 | -53 | ✔ (읽는 곳 0) | 중간 |
| E7 | 로컬 Core 2대 compose | `docker-compose-local-2nodes.yml` | 쓴 기록 1번(11/09). todo "로컬 2대 compose만 바꿔도 운영 배포"도 같이 사라짐 | -74 | | 중간 |
| E8 | 작은 것 | `check`에 건 `seedTest`(-3), Terraform output 2개(-9), 값 하나뿐인 매개변수 5개(-8), `ci.yml`의 `clean compileJava`, `.gitignore`의 MySQL 2줄 | | 약 -25 | ✔ (`seedTest`, output, MySQL) | 높음 |

## F. 운영 확인이 먼저인 것

| # | 무엇 | 먼저 볼 것 |
| --- | --- | --- |
| F1 | `Member.legacyPasswordHash`와 `members.password` 컬럼(main -5, test -10, migration 1) | 운영 `SELECT count(*) FROM members WHERE password IS NOT NULL`이 0인지 |
| F2 | `Role.ADMIN`, `createSocialMember`의 `role` 파라미터 | 운영에 ADMIN 행이 없는지. role claim 자체는 ticket-queue가 읽어서 유지 |
| F3 | Terraform `removed`·`import` 블록(-13) | `terraform plan`에서 변경 없음 |
| F4 | ALB `/health` 고정 응답 규칙(-20) | 저장소 밖 외부 모니터가 부르는지 |
| F5 | 이슈 폼 3개(최대 -610) | 이슈를 웹 화면으로 만드는지 |

## 봤지만 제안하지 않은 것

- 예외로 흐름을 나누는 만료 청소의 묶음 → 한 건씩 폴백, `releaseHold` 보상, 좌석 임대(ADR 0023): 데이터 정합성.
- `SeatSelectionStore`·`HoldStore` 인터페이스(구현 1개): `docs/architecture.md`가 "usecase는 Redis 구현을 직접 부르지 않는다"로 정함.
- `NoCompressionUpgradeStrategy`: Tomcat 11.0.24에 끄는 시스템 속성이 없음(jar 확인).
- `TimeOrderedKeys`(손으로 만든 UUIDv7): JDK 25에 표준 API 없음.
- `QueueMode.AUTO`·`FORCE_ON`: seed는 전부 `FORCE_OFF`지만 오픈 리허설 설계가 AUTO 회차를 씀.
- E4007용 만료 선택 10분 보관(ADR 0021), `ShowSeatMapBody` 바이트 캐시(측정 근거).
- `EncryptedCookieOAuth2AuthorizationRequestRepository`(D2-3), `DiscardingOAuth2AuthorizedClientRepository`, 모듈 공개 api 인터페이스(ADR 0014), `AuditorPrincipalApi`(ADR 0012).
- `ShowCursorCodec`: 3키 정렬과 판정 시각 고정이라 Spring Data keyset으로 표현되지 않음.
- 아키텍처 테스트 4개: 서로 다른 규칙을 봄. archfixture는 규칙이 위반을 잡는지 보는 유일한 장치.
- build.gradle 의존성: E3 말고는 전부 사용 중. `io.spring.dependency-management`를 `platform()`으로 바꾸면 오히려 줄이 늘어남.
- `seed/kopis/reschedule-dates.py`: 10/26 정리에서 일부러 남긴 도구.
- `src/main/resources/static`(108MB): 이미지 전부 시드가 참조. jar 크기는 todo X1.

## 감사 중 본 것(과잉 설계 아님)

- `booking/OrderTerminated.java:8,18` 주석이 아직 "취소와 만료 모두 발행"이라고 한다. 11/18부터 취소만 낸다.
- todo "로컬 compose의 Core가 default 프로파일로 뜬다"는 이 PC에서는 낡았다(`local-env/ticket-core.env` 1행이 `SPRING_PROFILES_ACTIVE=local`, 11/12 수정).
- FE 타입은 목록 응답의 `region`을 `{name, code}` 객체로 선언하지만 Core는 문자열 코드를 준다(`ticket-fe/src/features/shows/types/index.ts:19-22`). 화면 영향은 확인하지 않았다.
