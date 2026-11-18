# 남은 작업 (2026-10-25 주석·문서 조사, 2026-10-17 코드 리뷰)

2026-10-25 주석·문서 전수 조사에서 찾았지만 문서·주석 수정만으로 끝나지 않아 남긴 항목이다. 코드·설정·테스트를
바꾸거나 정책을 정해야 한다. 미해결 항목의 추적 원본은 [CONTRIBUTING](../CONTRIBUTING.md#이슈와-라벨)대로 GitHub
Issues이므로, 착수하거나 Issue로 옮긴 항목은 여기서 지운다. 각 항목의 줄 번호는 조사 시점(`67d197fae`) 기준이다.
작업 대화에서 나왔지만 하지 않은 일도 사용자가 승인하면 아래 해당 절에 같은 형식으로 더한다.

2026-10-17 전체 코드 리뷰에서 남은 항목도 함께 둔다. 수평 확장 논의에서 남은 결정과 구현은
[스케일 아웃 결정 목록](plans/scale-out-decisions.md)에 모았다. 2026-10-25에 `6fe601ec1` 기준으로 코드에 그대로
남아 있는지 grep으로 다시 확인했고, 동작을 실행해 확인하지는 않았다. 괄호 안의 번호(P0-1 등)는 그 리뷰 문서의 번호다.
"2026-11-09 리뷰 S1"·"10-28 B3"·"10-12 M14" 같은 번호는 저장소 밖 작업 폴더에 두었던 리뷰 보고서(2026-10-02·10-12·10-28·11-09)와
과잉 설계 감사(2026-10-26·11-09)의 번호다. 2026-11-16에 남은 항목을 master `49692720` 코드로 다시 확인해 이 문서로 옮기고
보고서는 지웠다. 리뷰 원문은 더 이상 없으므로 항목 본문이 원본이다.

## 2026-10-17 코드 리뷰에서 남은 수정

### 운영 재개 전 필수(보안)

- **WebSocket 연결 인증 우회(2026-11-09 리뷰 S1).** `WebSocketAuthInterceptor`는 `StompCommand.CONNECT`일 때만 JWT를
  검사한다. STOMP에는 연결 명령이 `CONNECT`와 `STOMP` 둘이 있고 Spring은 둘 다 연결로 처리하므로, `STOMP` 프레임으로
  연결하면 로그인 없이 `CONNECTED`를 받고 옛 좌석 주소를 구독할 수 있다. 후보: 조건을
  `SimpMessageType.CONNECT.equals(accessor.getMessageType())`로 바꾸고 `STOMP` 프레임 거부 테스트를 더한다.
- **WebSocket 프레임 인가(P0-1, 2026-11-09 리뷰 S2).** 인터셉터는 묶음 주소(`.../seats/batch`) SUBSCRIBE만 입장권으로
  검사한다. 클라이언트 SEND는 막지 않고, `WebSocketConfig`는 `enableSimpleBroker("/topic")`만 두어 SEND가 `/topic/**`로
  가면 Simple Broker가 그 인스턴스의 구독자 전원에게 그대로 보낸다(가짜 좌석 알림). 패턴 구독(`/topic/**`)과 옛 주소
  구독도 막지 않는다. 후보: 클라이언트 SEND 전부 거부, SUBSCRIBE 목적지를 좌석 토픽 두 형식으로 제한, CONNECT 없는
  세션의 프레임 거부. `WebSocketAuthInterceptorTest`의 "CONNECT가 아닌 프레임은 그대로 통과한다"도 바꾼다.
- **입장 토큰 fail-open(P0-3).** `application.yml`의 `security.admission.enforcement-enabled` 기본값이 `false`이고,
  `secret-key`에 공개된 32바이트 기본값이 있다. 후보: base 설정에서 기본 비밀값 제거(누락 시 기동 실패), 강제 여부를
  기동 로그에 남김, 장기적으로 비대칭 서명.
- **로그아웃.** `/api/v1/auth/logout`이 permitAll이 아니어서 액세스 토큰이 만료된 뒤 로그아웃하면 401이 나고 리프레시
  쿠키와 Redis 토큰이 남는다. 후보: 리프레시 쿠키만으로 로그아웃 허용, 쿠키는 항상 삭제, 멱등 200.
- **로그인 CSRF.** 일회용 로그인 코드가 로그인을 시작한 브라우저에 묶이지 않는다. 후보: authorize 시점의 nonce 쿠키나
  PKCE 방식 challenge를 교환 때 검증.
- **소셜 로그인 실패 처리.** `CustomOAuth2UserService.loadUser`의 예외가 `OAuth2AuthenticationException`으로 감싸지지 않아
  실패 핸들러를 건너뛴다. 같은 이메일 계정 자동 연결은 제공자가 검증한 이메일만 쓰므로(`OAuth2UserInfoMapper`) 문제가 아니다.
- **OAuth state 쿠키 누적(2026-11-09 리뷰, 추정).** 로그인을 시작할 때마다 state별 쿠키가 10분 동안 남는다
  (`EncryptedCookieOAuth2AuthorizationRequestRepository`). 짧은 시간에 여러 번 시작해 Cookie 헤더가 8KB를 넘으면 그
  브라우저의 모든 API가 400/431이 된다. 후보: 쿠키 하나에 최근 state 몇 개만, 또는 Redis 저장소(D4와 함께).
- **`/error` 인가(10-28 P2-2, 2026-11-09 리뷰 D5).** `ApiSecurityConfig`가 ERROR dispatcher를 허용하지 않아 필터 단계
  오류(소셜 로그인 예외 등)가 전부 401 "로그인이 필요합니다"로 바뀐다. 후보: `/error` permitAll 또는 ERROR dispatcher 허용.
- **OAuth 코드 교환 길이 상한(10-28 P2-3, L2).** 인증 없이 부르는 `ExchangeOAuth2TokenRequest.code`에 `@NotBlank`만 있어
  긴 문자열이 그대로 Redis 키가 된다. 후보: `@Size(max = …)`.
- **access token `aud`(10-12 M14).** access token에 audience가 없고 검증도 하지 않는다. Queue와 서명 키를 같이 쓰면 다른
  용도 토큰이 통과할 수 있다(queue 쪽 키 공유 여부는 확인하지 못함). 후보: `aud` 발급·검증.
- **운영 노출.** `/actuator/prometheus`와 Swagger가 permitAll이고 management 포트가 앱 포트와 같다. nginx 차단 여부는
  확인하지 못했다.
- **CI/CD.** `deploy.yml`이 태그로만 고정한 `appleboy/ssh-action`에 `SSH_KEY`를 넘기고 호스트 fingerprint를 검증하지
  않는다. 서버에는 push 권한이 있는 Docker Hub 자격 증명으로 로그인한다. 배포 secret에 environment 보호가 없어 아무
  브랜치에서나 운영 배포를 부를 수 있다(2026-11-09 리뷰 D1). Dependabot, Gradle wrapper 검증, `distributionSha256Sum`도
  없다(10-28 P2-7). 후보: 액션 커밋 SHA 고정, fingerprint, 읽기 전용 토큰, digest 배포, environment `production`(master만).

### 바로 고칠 결함

- **이벤트 재처리 정체(P0-2).** `EventPublicationMaintenance`가 `withMaxInFlight(4)`와 `withFilter(this::isRetryable)`를
  쓴다. Modulith 2.1.1은 최대 4건을 `publicationDate asc`로 읽은 뒤 필터를 메모리에서 적용하므로, 재시도 상한을 넘긴
  오래된 FAILED 4건이 생기면 이후 실패 publication은 재처리되지 않는다(바이트코드로 확인). 후보: 상한 초과 건을 FAILED
  집합에서 빼기, `maxInFlight` 조정, "poison 5건 + 정상 1건" 테스트.
- **청소가 커밋 실패 주문에서 멈춤(2026-11-09 리뷰 R3).** `ExpirePendingOrdersUseCase`는 어느 주문인지 모르는 실패를
  만나면 순회를 `break`하고, 다음 순회도 커서 0부터 같은 주문에서 멈춘다. 커밋 flush에서 실패하는 주문(예: 좌석 수가
  많아 `OrderTerminated`가 `serialized_event VARCHAR(4000)`을 넘음, 아래 "주문 좌석 수 상한")이 하나 있으면 그보다 id가
  큰 만료 주문 전부가 `EXPIRED`·`RELEASED` 알림을 못 받는다. 2026-11-09 `6c0bcec9`가 주문 생성 전 만료 즉시 정리를
  빼서, 청소 안 된 만료 PENDING이 유일 인덱스로 `E5004`를 내므로 그 주문들의 회원은 그 회차를 다시 주문하지 못한다.
  후보: `ExpireOrderUseCase.expireNext`의 try 안에서 `flush()`해 주문 id가 붙은 예외로 건너뛰기,
  `serialized_event`를 TEXT로. 2026-11-18 앞의 것을 `perf/order-expiration-batch`에 구현했다(미병합,
  [만료 청소 묶음](plans/order-expiration-batch.md) D2). 병합하면 이 항목을 지운다.
- **주문 청소 쿼리용 인덱스 없음(2026-11-09 리뷰 R2).** 청소는 서버마다 5초마다
  `status=PENDING AND expires_at<=now AND id>? ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED`로 찾는데, `orders`에는
  pk와 `(member_id, performance_id) WHERE status='PENDING'` 유일 인덱스뿐이다(전용 인덱스는 10/26 revert로 사라졌다).
  확정 주문도 `expires_at`이 과거라 pk를 따라 끝까지 걸을 수 있다(실행 계획은 추정). 후보: booking V6로
  `orders (expires_at, id) WHERE status='PENDING'` 부분 인덱스를 더하고(V5는 좌석 임대가 씀), 쿼리는 `@Query`로 상태를
  상수로 둬 부분 인덱스를 쓰게 한 뒤 운영에서 `EXPLAIN (ANALYZE, BUFFERS)`로 확인한다. 아래 "좌석 선택 만료·주문 만료"의
  "청소 조회 인덱스(지금 만들지 않는다)" 결정을 이것으로 바꿀지 함께 정한다.
- **판매 표시 기간 NULL(18).** `Show`의 `@Embedded DisplaySaleWindow`는 두 컬럼이 모두 NULL이면 `null`로 읽히고,
  `saleDisplayStatusAt` 등 getter가 NPE를 내 공연 상세와 목록 페이지가 500이 된다.
- **주문 좌석 수 상한(13).** `CreateOrderRequest.seatIds`에 `@Size`가 없고 `max_hold_seat_count`는 NULL을 허용한다.
  좌석이 많으면 `OrderTerminated`가 `serialized_event VARCHAR(4000)`을 넘어 주문 취소·만료가 500으로 롤백된다(만료는
  위 R3처럼 청소 전체를 멈춘다).
- **찜 개수 인덱스(17).** `LikeRepository.countByLikeTypeAndTargetId`는 `(like_type, target_id)`로 거르지만 인덱스는
  `member_id`로 시작한다. show 스키마에도 `performances.show_id`·`show_genres(show_id)` 보조 인덱스가 없어 공연 상세
  한 번에 인덱스 없는 조회가 4~5번이다(2026-11-09 리뷰 Q3, 엔티티 `@Index`를 지울 때 migration으로 옮기지 않았다).
- **좌석 선택 멱등성(14).** `RedissonSeatSelectionStore`의 선택 Lua는 키가 있으면 소유자와 무관하게 거절해, 같은 회원의
  재시도가 자기 좌석에 E4001을 받는다. 선택 한도가 hold 좌석을 세지 않는다.
- **지운 이벤트 클래스의 미완료 기록(2026-11-09 리뷰 R1).** Modulith는 publication에 이벤트 클래스(`Class<?>`)를 저장하고,
  Hibernate는 그 클래스를 찾지 못하면 조회 전체를 실패시킨다. 지금은 `OrderCreated`를 지웠으므로 운영
  `event_publication`에 그 미완료 행이 하나라도 있으면 이벤트 재처리 전체가 멈춘다. 후보: 운영 행 수 확인(사용자 승인
  필요), 있으면 정리 migration. `OrderTerminated` 필드 축소(아래 "정해야 할 것")도 같은 확인을 기다린다.
- **스케줄 작업이 WebSocket 브로커 스케줄러에서 돈다(10-28 B2).** WebSocket이 `TaskScheduler` 빈을 등록해 Boot 스케줄러
  풀 설정이 무시되고, 주문 청소·이벤트 재처리·`SeatStatusRelay` 묶음 전송이 그 스케줄러를 같이 쓴다. [스케일 아웃 결정
  목록](plans/scale-out-decisions.md)의 대응 "`spring.task.scheduling.pool.size`를 2로"는 효과가 없다. 후보: `taskScheduler`
  이름의 `ThreadPoolTaskScheduler` 빈(풀 2~3).
- **선택 만료 Worker의 조회 실패(10-28 B3).** `NotifyExpiredSelectionsUseCase.notifyPerformance`가 회차별 DB 조회를 try
  밖에서 한다. 조회가 실패하면 장부에서 이미 꺼낸 알림 최대 100건이 사라진다. 후보: 조회를 try로 감싸고 빈 Map으로 계속.
- **장부를 같은 ms에 꺼내면 알림이 빠진다(10-28 B5-2).** `RedissonSeatSelectionStore`의 장부 꺼내기가 점수 "현재 이하"
  (`'-inf', nowMillis`)로 꺼낸다. Redis는 만료 시각과 같은 ms에는 키를 살아 있다고 보므로, 그 ms에 꺼낸 항목은 "다시
  선택됨"으로 보고 `DESELECTED`를 영구히 건너뛴다. 후보: 점수 범위를 `'(' .. nowMillis` 미만으로.
- **커밋 응답 유실 때 보상 해제(10-28 B6).** `CreateOrderUseCase`는 주문 저장에서 예외가 나면 hold를 보상 해제하는데, 커밋은
  됐고 응답만 유실된 경우에도 지운다. 지금은 좌석 임대([ADR 0023](adr/0023-seat-lease-is-guarded-by-db.md))가 이중 판매를
  막아 화면만 틀어진다. 후보: 보상 전 `hold_key`로 주문 존재 확인.
- **Redis 선점 타임아웃(10-28 B5-1).** 선점 스크립트가 타임아웃으로 실패했지만 Redis에서는 실행된 경우, 주인 없는 hold가
  선점 시간 동안 남고 같은 회원의 재시도는 `E5004`를 받는다.
- **주문 조회 Swagger 설명(10-28 B5-4).** `OrderController`의 주문 조회 설명은 "만료 시각이 지나도 만료 처리 전에는
  PENDING"이라 하지만 `GetOrderStatusUseCase`는 만료 시각이 지나면 바로 `EXPIRED`로 응답한다. 문구만 고친다.

### 다음 대규모 판매 전

- **fail-fast 타임아웃(8).** `application*.yml`에 Hikari 크기·대기 시간, `statement_timeout`·`lock_timeout`, Redisson
  타임아웃 설정이 없다. 후보: 커넥션 대기 2~3초, DB 문장·락 타임아웃, Redisson 0.5~1초, 풀 고갈은 503과
  `Retry-After`.
- **좌석 이벤트 팬아웃(P0-4).** `SeatStatusRelay`는 옛 주소(`.../seats`)로 알림을 받는 대로 하나씩 그 회차 구독자 전원에게
  보낸다(보내는 수가 "알림 수 × 구독자 수"). 회차별 250ms 병합은 묶음 주소(`.../seats/batch`)에만 있고, outbound 큐·transport
  한도가 없다. 후보: FE가 묶음 주소로 옮기면 옛 주소 제거, 시퀀스 번호, outbound·transport 한도.
- **좌석맵·가용성 캐시(15).** 공연 좌석 배치도(`/shows/{showId}/seats`)는 2026-11-05 공연별 10분 동안 JSON·gzip 바이트를 담아
  그대로 보낸다. 좌석 상태(`/seats/status`)는 판매 편성 좌석 ID 목록만 회차별 10분 담고 판매 확정 좌석·Redis 점유는 요청마다 읽는다.
  남은 것: 회차 배치도(`/performances/{performanceId}/seat-map`)·가용성은 요청마다 좌석 전체를 읽고, 좌석 상태는 요청마다 15,000석
  JSON·gzip을 만들며 Redis 점유 목록을 통째로 읽는다(점유가 쌓이면 P-014). `Cache-Control`·ETag가 없다.
- **리프레시 토큰 회전(20).** `RefreshAuthTokenUseCase`가 토큰을 먼저 지운 뒤 DB로 회원을 확인한다. DB가 포화되면 토큰만
  사라져 로그아웃된다. 재사용 탐지와 해시 저장도 없다.
- **JVM·컨테이너(27).** `Dockerfile`은 `java -jar app.jar`뿐이다. 힙 비율, `ExitOnOutOfMemoryError`, 비root 사용자,
  에이전트 `ADD`의 checksum이 없다.
- **배포 중단(25).** 배포가 단일 컨테이너를 재생성하고 nginx를 재시작해 모든 WebSocket이 끊긴다.
- **배포 롤백과 migration(10-12 M9).** `deploy.yml`은 기동 실패 때 직전 이미지로 되돌리지만 Flyway는 앞으로만 가서, 새
  migration이 적용된 뒤면 두 이미지 모두 못 뜰 수 있다. `image prune -f`만 해 디스크에 이미지가 쌓인다.
- **종료 때 비동기 후처리 대기(2026-11-09 리뷰 H4).** `application.yml` 주석은 "주문 종료 후처리를 최대 10초 기다린다"고
  하지만, 이벤트 리스너는 `SimpleAsyncTaskExecutor`에서 돌아 `spring.task.execution.shutdown` 대기가 적용되지 않는다
  ([운영](operations.md)의 종료 설명도 같다). 후보: 리스너가 Boot의 `applicationTaskExecutor`를 쓰게 하거나 주석을 고친다.
- **공연 조회 상한(10-28 Q3-5, 2026-11-09 리뷰 N8).** 공연 상세(`GetShowDetailUseCase`)가 지난 회차까지 개수 상한 없이
  돌려주고, 공연 검색어(`ShowSearchRequest`)에 길이 상한이 없다.
- **공연 목록 장르 조인(10-12 M16).** `ShowQuerydslRepository`의 목록 조회가 장르 필터가 없어도 장르 3중 조인 + `GROUP BY`를 한다.
- **이벤트 archive 정리(10-28 Q3-6).** `EventPublicationMaintenance`의 매일 03시 archive 삭제가 `completion_date` 인덱스 없이
  모든 인스턴스에서 동시에 돈다.
- **캐시 상한(2026-11-09 리뷰 Q4, 다시 확인 안 함).** 공연장 좌석 등 새 Caffeine 캐시 상한이 대형 공연장 4개·회차 10개
  수준이라, 넘으면 캐시 전보다 더 많이 읽는다(주문 트랜잭션 안에서 공연장 좌석 전체). 후보: "동시 판매 회차 수 × 좌석 수"
  측정값으로 정하고 적중률을 지표로 본다.
- **좌석 알림 바이트(2026-11-09 리뷰 N2, 추정).** 250ms 묶음은 메시지 수만 줄이고 바이트는 "변경 수 × 구독자 수"다(초당
  1,000변경·구독 2,500이면 약 160MB/s). 후보: gatling 03에 STOMP 구독자를 붙여 송신량부터 잰다.
- **ClientAbort·406 로그(10-28 P2-1, L1).** 클라이언트가 연결을 끊은 경우와 406 등이 `GlobalExceptionHandler`에서 스택 포함
  ERROR 로그와 500으로 처리된다.
- **낮은 우선순위(2026-11-09 리뷰 Low, 다시 확인 안 함).** relay 묶음 중간 실패 시 남은 회차 유실(N3), 종료 때 알림 순서
  뒤집힘(N4), 후처리 실패 시 선택 한도 5분 막힘(N6), 찜 목록 빈 페이지에 `hasNext`(Q-N5), 포스터 108MB가 jar에
  들어감(X1, `src/main/resources/static`), `forward-headers-strategy: framework`가 X-Forwarded를 무조건 믿음(L3, nginx 의존),
  잘못된 Authorization 헤더마다 WARN 로그(L5).

### 수평 확장 구현(ADR 0022 채택 뒤)

[스케일 아웃 결정 목록](plans/scale-out-decisions.md#결정-뒤-구현할-것)으로 옮겼다.

## 코드·설정·테스트 수정

### 로컬 캐시 `cache_*` 지표 노출 확인

[운영](operations.md#core-용량-관측)의 Caffeine 캐시는 `recordStats()`를 켰지만 `cache_*` 지표가 `/actuator/prometheus`에 나오는지
실행으로 확인하지 않았다. 다음 운영 측정 때 확인한다. 서비스 이름(`ticket-be`)은 2026-11-12에 맞췄다.

### queue 운영 Agent에 docker·프로세스 수집이 켜져 있다

- 사실: `ticket-queue/deploy/docker-compose.yml`의 `datadog-agent`는 `DD_PROCESS_AGENT_ENABLED: "true"`이고, docker 체크를
  끄는 빈 `docker.d` 마운트와 `DD_HOSTNAME`이 없다. 이 compose는 배포 때마다 서버 파일을 덮어써서 서버에서 고쳐도 사라진다.
- 영향: Core에서 15초마다 dockerd·containerd가 약 1코어를 쓰게 한 docker 수집(2026-11-10)이 queue에도 그대로 있어, 대기열을
  켜는 측정(Core 수용량 9단계)에서 같은 15초 멈춤이 숫자를 흔들 수 있다. Live Processes는 학생 팩 Pro에서 볼 수 없는데 CPU만 쓴다.
  호스트 이름이 EC2 ID라 Datadog 알림의 `host:ticket-queue-prod` 범위에 값이 안 들어온다.
- 후보: [Datadog 순서서](../ops/datadog/next-start-runbook.md) 4단계의 "제안" 블록(`DD_HOSTNAME`, `DD_PROCESS_AGENT_ENABLED: "false"`,
  빈 `docker.d` 마운트)을 queue 저장소 compose에 넣어 배포한다. queue EC2는 루트 볼륨이 없어 9단계 전에 스냅샷 복원부터 해야 한다.

### "[ecs] Datadog Agent 체크 실패" 알림이 늘 데이터 없음이다

- 사실: [알림 정의](../ops/datadog/monitors/ecs-agent-check-degraded.json)는 서비스 체크 `datadog.agent.check_status`를
  `check`별로 본다. 2026-11-12 Core Agent가 postgres·nginx·openmetrics 모두 `[OK]`인데도 알림 상태는 No Data이고 그룹이 하나도
  없었다. 2026-11-17 범위를 `ecs_cluster:ticket`으로 바꾼 뒤 ECS 서버 4대가 보고 중일 때도 No Data였다. Agent가 이 서비스 체크를
  성공 때도 보내는지 확인하지 못했다.
- 원인(2026-11-17 확인): Agent는 `integration_check_status_enabled`가 기본 꺼짐이라 이 서비스 체크를 아예 보내지 않는다
  (datadog-agent `pkg/collector/worker/worker.go`, 릴리스 노트 "disable-datadog-agent-check-status").
- 조치: 데몬 Agent 태스크 정의를 Terraform으로 옮기며(`ops/terraform/ecs.tf`) 점검 전용 Agent와 함께
  `DD_INTEGRATION_CHECK_STATUS_ENABLED=true`를 넣었다. 아직 `apply`하지 않았다.
- 남은 일: 다음 `apply -var on=true` 뒤 알림 상태가 No Data에서 OK로 바뀌고 그룹(`host`·`check`)이 생기는지 확인한 뒤 이 항목을 지운다.

### `architectureTest`가 `ArchitectureRulesTest`의 규칙을 돌리지 않는다

- 사실: `src/test/java/com/ticket/ArchitectureRulesTest.java`에 JUnit `@Tag("architecture")`만 있고 ArchUnit
  `@ArchTag`가 없다. ArchUnit JUnit 엔진은 `@ArchTag`만 읽으므로 `architectureTest`(`includeTags 'architecture'`)에서는
  `@Test` 6개만 돌고 `@ArchTest` 규칙 12개(계층 방향, api 순수성 등)는 돌지 않는다. 2026-10-25에 실행해 6건만 도는 것을
  확인했다. 태그 필터가 없는 전체 `test`와 CI에서는 돈다.
- 영향: AGENTS.md·skill·`build.gradle` 주석이 안내하는 대로 `architectureTest`만 돌리면 계층 규칙이 검증됐다고 믿게 된다.
- 후보: `@ArchTag("architecture")`를 함께 붙이고 `architectureTest` 실행 건수가 늘었는지 확인한다.

### 로컬 compose의 Core가 default 프로파일로 떠서 Flyway가 꺼진다

- 사실: `docker-compose-local.yml`의 `core` 서비스, `Dockerfile`, `application.yml`, `../local-env/ticket-core.env`
  어디에도 `SPRING_PROFILES_ACTIVE`가 없다. default 프로파일은 `spring.flyway.enabled: false`다. 실제 기동으로는
  확인하지 않았다.
- 영향: 새 migration(예: booking V4)이 적용되지 않은 채로 부하를 잴 수 있다. gatling-test `reset-local.ps1`의
  "Core가 기동하며 Flyway로 스키마를 만든다"도 성립하지 않을 수 있다.
- 후보: compose `core` 환경에 `SPRING_PROFILES_ACTIVE: local`을 넣고 기동 로그에서 Flyway 적용을 확인한다.

### 주문 생성이 모든 무결성 위반을 E5004로 바꾼다

- 사실: `CreateOrderUseCase`는 같은 회원·회차 PENDING 유일 인덱스 위반을 E5004(409)로 바꾸려고
  `DataIntegrityViolationException`을 통째로 잡는다.
- 영향: 다른 NOT NULL·길이 위반도 "진행 중인 주문" 409로 응답해 원인을 가린다. 발생 가능성은 낮다.
- 후보: 제약 이름(`uk_orders_pending_member_performance`)으로 걸러 그 경우만 E5004로 바꾼다.

### 회차 시작 시각의 null 계약이 세 곳에서 다르다

- 사실: 스키마에서 `performances.show_id`·`start_time`은 nullable이다. `ShowQuerydslRepository`의 `required()`는
  "NOT NULL 컬럼"이라며 null이면 예외를 던지고, 공개 snapshot(`PerformanceSummarySnapshot`, `PerformanceSaleSnapshot`)은
  시작 시각을 `@Nullable`로 선언한다.
- 후보: 스키마에 NOT NULL을 걸지(migration·운영 데이터 확인), `@Nullable`을 지울지, 단언을 지울지 하나로 정한다.

### 회차 표시값 10분 캐시 사이에 등급이 추가되면 주문이 500이 된다

- 사실: `PerformanceSaleHeaderReader`는 등급 표시값까지 회차별 10분 캐시한다. 그 사이 등급이 추가되면 등급별 잔여석
  응답에서 빠지고, 그 등급 좌석의 주문은 `PendingOrderCreator`가 등급 표시값을 찾지 못해 `IllegalStateException`(500)이 된다.
- 영향: 지금은 등급을 바꾸는 관리 기능이 없어 낮다. 관리 기능을 만들 때 캐시 무효화를 함께 정한다.

### 테스트가 이름이나 주석이 말하는 것을 검증하지 않는다

- `src/test/java/com/ticket/member/persistence/MemberSocialAccountPersistenceTest.java`: orphanRemoval·CascadeType.REMOVE가
  붙으면 실패한다고 주석에 적었지만, 탈퇴는 soft delete라 두 설정이 붙어도 통과한다. 실제 방어는
  `MemberSocialAccountMappingTest`다. 주석을 고치거나 실제로 잡는 사례를 만든다.

### 쓰이지 않는 테스트 대역

- `LikeModuleTests`·`ShowModuleTests`의 `MemberLookupApi` mock은 쓰는 bean이 없다. booking·like·venue 모듈 테스트의
  `JPAQueryFactory` mock도 해당 모듈 production 코드가 쓰지 않는다.

### 이슈 템플릿이 꺼진 Discussions로 안내한다

- 사실: `.github/ISSUE_TEMPLATE/config.yml`이 Discussions 링크를 두지만 저장소는 `has_discussions: false`다.
- 후보: 링크를 지우거나 Discussions를 켠다.

### 로컬 2대 compose만 바꿔도 운영 배포가 된다

- 사실: `deploy.yml`의 `paths-ignore`에 `docker-compose-local.yml`은 있지만 `docker-compose-local-2nodes.yml`은 없다.
- 영향: 로컬 측정용 파일만 고친 master push가 운영 배포를 부른다.
- 후보: `paths-ignore`에 더한다.

### booking·seat Redis 저장소가 서로와 websocket에 기댄다(10-28 A1)

- 사실: `RedissonHoldStore`와 `RedissonSeatSelectionStore`가 서로의 key 클래스와 `websocket.SeatStatusRelay`를 import한다.
- 영향: 저장소 하나를 고치면 다른 쪽과 relay까지 같이 봐야 한다. 모듈 경계 위반은 아니다(같은 booking 모듈).
- 후보: 공유 key 규칙과 relay 채널 이름을 한 곳으로 모은다.

### 계층 폴더와 맞지 않는 클래스(10-28 A2·A3·S1)

- 사실: `booking/seat/port`에는 record(`SeatStatusEvent`) 하나만 있다. 조회 조립인 `SeatOccupancy`와 `SeatSelectionService`가
  `domain` 폴더에 있다. `ShowQuerydslRepository`(약 590줄, persistence)가 `show.usecase` 타입 8개를 import해 의존 방향이
  거꾸로다.
- 후보: 폴더를 옮기고 [아키텍처](architecture.md)의 계층 설명과 맞춘다. ArchUnit 규칙이 이 방향을 막지 않는 이유도 확인한다.

### 테스트 컨텍스트에서 Worker가 돈다(10-28 T3)

- 사실: `src/test/resources/config/application.yml`에 `worker.enabled`가 없어 거의 모든 Spring 테스트 컨텍스트에서 청소·장부
  Worker 스케줄이 돈다.
- 영향: 테스트가 느려지고, 스케줄이 테스트 데이터를 건드려 가끔 실패할 수 있다.
- 후보: 테스트 기본값을 `false`로 두고 Worker를 보는 테스트만 켠다.

### 빠진 테스트(10-28 T2·T5)

- relay 통합 테스트(`SeatStatusRelayIntegrationTest`)가 운영 배선이 아니라 테스트용 배선을 쓴다.
- 주문 상세의 만료 판정, 선택 만료 Worker의 DB 조회 실패, 청소가 두 순회 연속 같은 주문에서 멈추는지를 보는 테스트가 없다.

### main에 없는 패키지에 있는 테스트(10-28 6.3)

- 사실: `booking/order`·`booking/seat`·`like`·`member`의 `persistence` 테스트 패키지 일부가 main에 없는 패키지다
  (예: `LikeRepositoryPagingTest`).
- 후보: 대상 클래스가 있는 패키지로 옮긴다.

### ADR이 지운 `AuditorPrincipal` 이름을 쓴다

- 사실: 실제 이름은 `shared/api/AuditorPrincipalApi`인데 ADR 0011·0012·0014·0018이 옛 이름을 쓴다.
- 후보: 각 ADR에 갱신 메모를 단다(본문은 결정 당시 기록이라 그대로 둔다).

## 정해야 할 것

### 측정 사다리 상한과 확정 규칙

[Core 수용량](core-capacity.md#측정-순서) 5단계는 50 users/sec까지 오르고 확정 규칙이 없다.
core-capacity skill(`.agents/skills/core-capacity/SKILL.md`)은 100 users/sec까지 오르고 "C를 새 회차로 두 번 더 재서
세 번 모두 PASS면 확정"한다. 2026-10-25 운영 측정은 60 users/sec까지 쟀다. 원본(core-capacity.md)을 어느 쪽으로 정할지
결정한 뒤 두 문서를 맞춘다.

### 주석의 `ponytail:` 표식

`GetSaleOpeningSoonShowsPageUseCase`, `RedissonHoldStore`, `SeatSelectionRedisKey`, `ShowSeatMapController`에 미뤄 둔 작업 표식이 있지만 표기
규칙이 문서에 없다. Issue로 옮길지, 규칙을 문서화할지 정한다.

### 수평 확장

[스케일 아웃 결정 목록](plans/scale-out-decisions.md)으로 옮겼다.

### 좌석 선택 만료·주문 만료

2026-10-26에 멈췄다가 2026-10-28에 결정을 모두 마치고 구현했다(브랜치 `feat/expiration-and-seat-lock`,
[ADR 0022](adr/0022-seat-status-relay-and-single-expiration-claim.md) 채택). 결정 근거와 고르지 않은 안은
[스케일 아웃 결정 목록](plans/scale-out-decisions.md) D2-1·D2-2에 있다. 아래 "계획"은 사용자가 준 구현 계획(저장소에
없음)이고, 번호는 그 계획의 절 번호다.

정한 것:

- **좌석 알림 relay(D2-1).** Redis pub/sub relay로 모든 인스턴스에 나눈다. 채널 하나, 받는 쪽은 상한 없는 단일 스레드다.
  FE가 좌석 상태를 화면 진입 때 한 번만 읽고 그 뒤로는 WebSocket으로만 바꾸기 때문이다(FE 수정 불가). 구현했다가
  되돌렸다(`96036b8e` → `0ef9b371`). 되돌린 relay 테스트가 메시지를 못 받은 원인은 task executor 스레드 1개에 구독
  executor를 따로 주지 않은 테스트 설정으로 추정한다.
- **만료 처리(D2-2, 2026-10-28).** Redis 만료 알림을 쓰지 않는다.
  - 주문 선점 만료: `HoldKeyExpirationHandler`를 지우고, 짧은 주기 DB 청소(지금 `ExpirePendingOrdersUseCase`의
    `@Scheduled`)로 처리한다. 같은
    주문은 한 인스턴스만 처리한다(아래 중복 방지). 정보가 DB에 있으므로 DB만 보고 정한다.
  - 좌석 선택 만료: 선택 Lua가 선택 키와 함께 Redis 장부(Sorted Set, 값 "회차:좌석", 점수 만료 시각)에 쓰고, Worker가
    시각이 지난 항목을 Lua 한 번으로 꺼내 한 인스턴스만 처리한다. 좌석이 비어 있으면 같은 Lua 안에서 relay로
    `DESELECTED`를 보낸다. 정보가 Redis에만 있어 장부와 선택 키가 어긋나지 않는다.
  - 둘 다 구현하고 `RedisExpirationListenerConfig`(keyspace 구독과 기동 시 `CONFIG SET`)를 지웠다.
  - 계획 2.1·2.2(좌석 선택 만료 스케줄러를 두지 않고 keyspace `expired`를 쓴다)와 다르다. 2026-10-26의 좌석 선택
    claim 결정은 이것으로 대체됐다.
- **주문 청소의 중복 방지(2026-10-28).** 모든 인스턴스가 청소하고, 주문 한 건마다 트랜잭션을 열어
  `FOR UPDATE SKIP LOCKED`로 다른 인스턴스가 잠그지 않은 만료 주문 하나를 잠가 처리한다. 계속 실패하는 주문은
  `id > 마지막으로 본 id`로 같은 실행에서 다시 잡지 않는다. 계획 3.3·3.4("한 대만", Redis 분산 락)와 글자 그대로는 다르다.
- **주문 유효성의 기준(2026-10-28).** 주문이 살아 있는지는 상태가 아니라 만료 시각으로 정한다. 결제 확정·취소·상태 조회는
  상태가 PENDING이어도 만료 시각이 지났으면 끝난 주문으로 다룬다(결제 확정 거절, 취소 거절, 조회는 `EXPIRED`). DB
  상태를 바꾸는 일은 청소만 한다(계획 3.1). 예외는 아래 "만료된 주문이 새 주문을 막을 때"다. 상태만 보면 만료와 청소
  사이에 다른 사용자가 같은 좌석을 주문한 뒤 원래 주문이 결제되어 이중 판매가 된다. 상태 조회 응답 변경은 API 계약
  변경이라 FE 사용처를 확인한다.
- **청소 주기와 실행당 상한(2026-10-28).** 기본 5초(설정값), 실행당 상한 없음, 스케줄러 스레드는 기본값 1개 그대로.
  한 건씩 처리해 메모리·연결이 서버당 하나라 계획 3.7의 상한이 막을 문제가 없다. 계획 3.7과 다르다.
- **만료된 주문이 새 주문을 막을 때(2026-10-28).** 같은 회원·회차의 새 주문이 기존 PENDING 때문에 E5004로 막힐 때
  (주문 전 확인 또는 유일 인덱스 위반), 그 주문의 만료 시각이 지났으면 그 자리에서 `EXPIRED`로 바꾸고 다시 진행한다.
  평소 주문 경로에는 비용이 없다. 계획 3.1("DB 상태 변경은 백그라운드만")의 예외다. 2026-11-09 `6c0bcec9`가 주문 생성
  전 진행 중 주문 조회와 함께 이 즉시 정리를 뺐다. 지금은 청소 전 만료 PENDING이 몇 초 동안 `E5004`를 내고, 청소가
  멈추면 계속 낸다(위 "청소가 커밋 실패 주문에서 멈춤").
- **좌석 선택 장부·Worker(2026-10-28).** 전역 Sorted Set `seat:select:expiry`(값 "회차:좌석", 점수 Redis `TIME` 기준 선택
  만료 시각). 모든 인스턴스가 1초마다 Lua로 최대 100개 꺼내며 지우고(꽉 차면 바로 다시), 비어 있는 좌석만 relay로
  `DESELECTED`. 꺼낸 뒤 죽으면 그 알림은 버린다. 좌석 해제·주문 생성 때 장부 항목은 지우지 않는다.
- **좌석 락과 relay 발행 위치(2026-10-28).** 좌석 락을 걷어내고, 상태 변경·만료 장부 등록·relay `PUBLISH`를 스크립트
  하나에서 한다([좌석 분산 락 다시 설계하기](plans/seat-lock-redesign.md) C안). 구현했고 락 패키지는 `004b66b1`에서 지웠다. gatling-test의 `E6003`
  판정 규칙을 함께 고친다. 선점 인덱스도 `RSetCache`에서 선택 인덱스와 같은 일반 Sorted Set(Redis `TIME` 기준)으로 바꾼다.
- **관측 지표(2026-10-28, 계획 6절).** 청소 지연, 좌석 장부 적체, relay 전달 큐(`executor_queued_tasks`), 늦은 승인 자동
  취소 건수를 본다. 임계값은 구현·부하 측정 뒤에 정한다. 좌석 전체 재동기화 주기는 D2-5에서 보류, Redis 클러스터 대응은
  D1-5에서 정한다.
- **청소 조회 인덱스(2026-10-28).** 지금 만들지 않는다. 청소를 구현할 때 주문 500만 건 seed로 실행 계획을 보고 느리면
  추가한다(migration 규칙: 보조 인덱스는 측정으로 필요가 확인된 것만). 추가하면 운영 `orders` 행 수를 보고 일반
  `CREATE INDEX`와 `CONCURRENTLY` 중에서 고른다.
- **결제 마감(2026-10-28, 결제가 붙는다고 가정).** 결제는 승인까지 주문 만료 시각 안에 끝나야 하고, 넘으면 취소한다.
  승인 요청 직전에 만료 시각을 확인해 지났으면 요청하지 않고, 승인 응답이 만료 뒤에 오면 확정하지 않고 PG에 결제 취소를
  요청하며, 결과를 모르는 결제는 PG 결제 조회로 확인해 취소한다. 확정 때는 좌석 임대를 `RESERVED`로 바꾸는 문장 하나로 좌석이 아직 이 주문
  것인지도 본다([ADR 0023](adr/0023-seat-lease-is-guarded-by-db.md)). 결제 페이지에 들어갈 때 시간을 늘리지 않는다.

남은 것:

- **다중 인스턴스 검증.** relay 전달과 주문 청소의 SKIP LOCKED 분담은 `bootstrap/scaleout/TwoInstanceE2ETest`가 본다.
  장부 Worker가 같은 항목을 한 번만 꺼내는지만 남았다.
- **계획 4절 시나리오 중 테스트가 없는 것.** 선택 키 삭제와 hold 생성 사이 장애, WebSocket 재접속, Worker가 꺼낸 뒤
  장애, 장부 적체, 주문 만료 수만 건 적체, 재시작 뒤 복구. 나머지(만료 직후 재선택, 다시 선택된 좌석의 만료 무발행,
  선점 좌석 선택 거절, 잠긴 주문 건너뛰기, 실패 주문 건너뛰기, TTL로 풀린 hold의 RELEASED)는 통합·단위 테스트가 있다.
- **청소 조회 인덱스.** 위 "주문 청소 쿼리용 인덱스 없음(R2)"으로 옮겼다.
- **수용량 판정의 과부하 신호.** 좌석 락을 걷어내 Core가 `E6003`을 내지 않는다. gatling-test 판정의 "과부하(`E6003`)
  1명 이상이면 FAIL"은 이제 걸리지 않으므로, 대신 볼 신호를 정하고 [Core 수용량](core-capacity.md)과 gatling-test를
  고친다.
- **결제 마감 구현.** 결제를 붙일 때 승인 직전 만료 확인, 늦은 승인 자동 취소, 결과 모르는 결제의 조회·취소, 늦은 승인
  자동 취소 건수 지표를 넣는다.
- **좌석 장부 클러스터 대응.** Redis Cluster로 가기 전에 전역 장부를 회차별 장부와 회차 목록으로, hold 메타 키에 회차
  hash tag를 붙인다(D1-5).

### 리뷰 항목의 Issue 이전

리뷰 항목과 이 문서의 항목을 GitHub Issue로 옮길지 정한다. 2026-10-17 리뷰 원문 브랜치(`docs/codebase-review-scale-out`)는
2026-11-06 브랜치 정리 때 지웠다.

### 과잉 설계 감사(2026-11-09)에서 남은 결정

- **`ModularityTests`의 승인 DAG.** 모듈 의존을 손으로 적은 목록과 대조하는 테스트를 남길지 정한다. 추천은 유지(의존이
  새로 생기면 리뷰에서 보이게 하는 장치다).
- **OAuth 성공·실패 리다이렉트 설정 합치기.** `application-prod.yml`의 두 URL을 base URL 하나로 합칠 수 있는지는 운영
  `.env` 값을 먼저 봐야 한다.
- **`OrderTerminated` 필드 축소.** 6개 필드를 `orderId`·`holdKey` 둘로 줄인 커밋이 로컬 브랜치
  `refactor/order-terminated-fields`에 있다. 직렬화 형식이 바뀌므로 운영 `event_publication`의 미완료 행을 확인한 뒤
  배포한다(위 R1). 들어가면 R3의 `VARCHAR(4000)` 초과 위험도 사라진다.
- **seed·KOPIS README 중복.** `seed/README.md`와 KOPIS 도구 README가 같은 절차를 적는다. 추천은 그대로 두기(읽는 사람이 다르다).
- **하지 않기로 한 단순화.** 감사가 제안했다가 철회한 것은 다시 제안하지 않는다. 15,000석 배치도 응답 클래스 합치기(응답
  +35%), `JwtAccessTokenCodec`을 Nimbus verifier로(만료 경계·오차가 다름), `SeatStatusRelay`를 `@Scheduled`로(스케줄러
  1스레드라 알림이 밀림), `SchedulingConfigTest` 삭제(worker 끄기를 보는 유일한 테스트), `*SlicingSchemaTest` 삭제(엔티티
  validate를 다른 테스트가 안 봄), `check-docs.sh` 실패 분기 삭제(`set -e`가 없어 조용히 통과), `verifySeedNotInBootJar` 삭제,
  장르 매핑 `hash32` 교체(분포 근거가 주석에 있음), `PerformanceSeatStateRow.state` 캐시(선택 판정이 씀).

## ECS 전환(2026-11-16)에서 남은 것

[ECS 수동 구성](plans/ecs-manual-setup.md) A~J를 마치고 `ops/terraform`으로 가져와 측정용으로 켜고 끄는 상태에서 남은 일이다.
지금 구성은 수용량 측정과 비용에 맞춰 단순하게 둔 것이라, 실사용자를 받기 전에 아래 "운영 전" 절을 먼저 한다.

### 켜고 끄기·관리

- **RDS 자동 재시작.** AWS는 멈춘 RDS를 7일 뒤 저절로 켠다. 끈 날부터 7일이 되기 전에 `terraform apply -var on=false`를 다시 실행한다.
- **켤 때 RDS 시작 실패.** 2026-11-17 `apply -var on=true`가 `aws_rds_instance_state`에서 "unexpected state 'stopped'"로
  실패했다(시작 요청 직후 상태를 읽어 생긴 것으로 추정). `aws rds start-db-instance`로 직접 시작한 뒤 다시 apply하면 됐다.
  자동 측정(`/core-capacity prod-ecs`)이 켜기에서 멈추지 않게 고친다.
- **측정용 서버 묶음의 CloudFormation 스택.** 콘솔이 만든 스택이 measure 시작 템플릿·Auto Scaling 그룹·용량 공급자를 아직
  함께 소유한다. 스택을 지우면 Terraform이 관리하는 이 셋도 지워지므로, 스택에서 떼어 낸(retain) 뒤 지울지 그대로 둘지 정한다.
- **용량 공급자가 서버를 0대로 줄이지 않는다.** 2026-11-16 태스크 0개, Datadog 에이전트 서비스 삭제 뒤에도
  `CapacityProviderReservation`이 100에 머물러 서버 3대를 직접 종료했다. 원인을 찾는다. 수동 절차는 [Terraform README](../ops/terraform/README.md).
- **Terraform 밖 자원.** 기본 VPC, RDS 본체, ECR 저장소, SSM 비밀값은 콘솔에서 바꾸면 기록이 남지 않는다. 가져올지 정한다.
- **Datadog 에이전트 이미지 버전 고정.** 태스크 정의가 `public.ecr.aws/datadog/agent:7`이라 켤 때마다 7.x 부 버전이 바뀔 수 있다.
- **옛 EC2 배포 job 정리.** Core·queue `deploy.yml`의 SSH 배포는 `legacy_ec2` 수동 실행 때만 돈다. 옛 서버를 없애면 job과
  저장소 비밀값(SSH 키, 서버 주소, Docker Hub 비밀번호)을 지운다(E-11-3).
- **켜 둔 채 FE·scheduler 배포.** t3.small은 awsvpc 태스크가 2개뿐이라 misc 최대 2대로 자리를 뒀지만, 2026-11-17 켤 때
  scheduler 배포가 겹쳐 서버 2대에 하나씩 나뉜 채 남았다. Core만 잴 때 scheduler를 0으로 둘지 정한다.
- **수동 구성 문서에 이번에 겪은 것 반영.** 새 보안 그룹의 아웃바운드 규칙이 비면 서버가 ECS에 등록되지 못한다. DAEMON
  태스크가 남으면 서버가 줄지 않는다. 두 가지를 [ECS 수동 구성](plans/ecs-manual-setup.md) 해당 단계에 적는다.

### 운영 전(실사용자를 받기 전)

한 곳이 죽으면 서비스 전체가 멈추는 구성이다. 비용이 크게 늘어(NAT 2개, Redis·RDS 2배) 따로 정한다.

- **가용 영역 2곳.** 태스크가 2c 한 곳에만 뜬다(`private_2a`는 비어 있음). 서비스 서브넷에 2a를 더하고 서버 묶음도 두 영역에 둔다.
- **NAT 영역마다.** NAT가 2c에 하나라 죽으면 Core가 카카오 로그인·Datadog·ECR에 못 나간다.
- **Redis 복제본·자동 장애 조치.** 노드 1개다. 죽으면 좌석 선점이 사라진다. 켤 때마다 빈 상태로 만드는 것(E-6)도 운영에서는 바꾼다.
- **RDS Multi-AZ.** 2026-11-17 확인 Single-AZ, 백업 7일.
- **Core 최소 2개.** 평소 1개라 배포·장애 중 처리할 태스크가 없을 수 있다.
- **서비스 자동 확장.** 측정으로 대수별 수용량과 확장 곡선(D0-1)을 얻은 뒤, 오픈 전 예약 확장과 CPU 기준 자동 확장·상한을 정한다.
  새 Core가 요청을 받기까지 약 5분(서버 부팅 + 기동)이라 순간 폭증에는 예약 확장이 먼저다.
- **켜고 끄는 구조.** 운영에서는 ALB·NAT·Redis를 지우지 않는다. `on` 변수를 운영 환경에서 어떻게 할지 정한다.

### 보안

- **WAF.** ALB 앞에 WAF가 없고, `oneticket.site`·`queue`는 측정 때문에 Cloudflare 프록시를 끈다(E-10). 운영 때 둘 중 하나를 켠다.
- **ECR 이미지 태그 덮어쓰기 금지.** 저장소 3개가 `MUTABLE`이다. 커밋 해시 태그라 실제 위험은 작지만 `IMMUTABLE`이 보통이다.
- **ALB 삭제 보호.** 켜고 끄는 구조라 꺼 뒀다. 운영에서 켠다.
- **공개 저장소의 AWS ID.** `ops/terraform`에 계정·VPC·서브넷·보안 그룹 ID와 상태 버킷 이름이 있다(2026-11-17 그대로 올리기로 함).
  자격 증명은 없다. 운영 전 다시 볼지 정한다.

## 다른 저장소

- gatling-test의 capacity 스크립트 README(`../gatling-test/scripts/capacity/README.md`)는 03 시나리오를 다섯 요청으로, 조회 응답에 공연 요약·주문 조회를 넣어
  적고 있다. Core 쪽 [Core 수용량](core-capacity.md#왜-userssec인가)은 세 요청이다.
