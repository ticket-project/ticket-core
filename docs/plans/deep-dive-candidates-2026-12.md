# 깊게 볼 개선 후보 (2026-12-04)

master `777de77c` 기준. 예매 쓰기, 좌석 조회·알림, 보안·인증·회원, DB·데이터 증가, 공연 목록·상세, 설정·운영 여섯 영역의 코드와
문서를 읽어 "원인 분석과 설계 비교가 필요한 문제"를 모으고 겹치는 것을 합쳤다. 빌드·테스트·부하는 돌리지 않았다.

- **근거**의 "(코드 확인)"은 이 문서를 쓸 때 해당 파일을 다시 읽어 맞춘 근거다. 표시가 없는 근거는 조사 보고만 있으므로 착수 전에 다시 본다.
  크기·빈도 같은 숫자는 따로 적지 않으면 계산값이나 추정이다.
- **깊이**는 원인 분석·설계 비교·검증이 얼마나 필요한지, **영향**은 사용자·운영·데이터에 미치는 크기다(각 1~5).
- 주문 생성 뒤 Redis 선점 표시를 이벤트 보관함으로 보내는 비용(gatling-test `docs/capacity-log/2026-12-03-prod-ecs-core2-adr0025.md`
  P-062)은 따로 다루므로 뺐다.
- 착수하는 후보는 [CONTRIBUTING](../../CONTRIBUTING.md#이슈와-라벨)대로 GitHub Issue로 옮겨 추적한다. Issue #332~#366 본문과
  겹치는지는 확인하지 않았다.

## 먼저 처리할 위험

깊지는 않지만 그대로 두면 위험한 것이다.

- **꺼 둔 동안 도메인이 반납된 IP를 가리킨다.** `on=false`이면 `oneticket.site`·`origin.oneticket.site`가 2026-11-19에 종료한 EC2의
  IP `52.78.178.36`을 가리킨다(`ops/terraform/dns.tf:15-16`, 코드 확인). 그 IP를 받은 다른 AWS 사용자가 이 도메인으로 인증서를 받거나
  접속을 가로챌 수 있다(서브도메인 탈취). 방향: 꺼질 때 레코드를 지우거나 정적 안내 페이지를 가리키게 하고, CAA 레코드로 인증서
  발급처를 제한한다.
- **앱이 RDS 마스터 계정으로 접속한다.** `SPRING_DATASOURCE_USERNAME`이 `postgres`다(`ops/ecs/ticket-be.json`, 코드 확인). 방향:
  Flyway 전용 계정(`spring.flyway.user`)과 DML 권한만 가진 앱 계정으로 나눈다.
- **STOMP 구독 수에 상한이 없다.** 구독 검사는 인증과 주소 형식, 묶음 주소의 입장 검사만 본다(`WebSocketAuthInterceptor.java:100-126`,
  코드 확인). 한 세션이 구독 번호만 바꿔 같은 회차를 수천 번 구독하면 좌석 변경마다 전송이 그만큼 늘어난다. 방향: 세션당 구독 수를
  제한하고 같은 주소 중복 구독을 거절한다.
- **운영 CORS가 `http://localhost:3000`을 credentials와 함께 허용한다**(`APP_CORS_ALLOWED_ORIGINS`, `ops/ecs/ticket-be.json`, 코드 확인).
  리프레시 쿠키가 SameSite=None이므로(`RefreshTokenCookieWriter.java:11`, 코드 확인) 사용자 PC의 3000번 포트에서 도는 페이지가 `/api/v1/auth/refresh`를 부를 수 있다. 로컬 FE로
  운영 API를 쓰는 흐름이 실제로 있는지 확인한 뒤 뺀다.

## 깊게 볼 후보

깊이×영향 순이다.

### 한 계정이 좌석을 묶어 두기: 동시 8석, 탈퇴·재가입·봇으로 그 이상

- **범주**: 비즈니스 규칙·보안·동시성. 깊이 5, 영향 5.
- **문제**
  - 1인 한도는 회원별 선택 인덱스만 센다(`RedissonSeatSelectionStore.java:47`, 코드 확인). 주문하면 선점 표시가 그 좌석을 선택
    인덱스에서 지운다(`RedissonHoldStore.java:54`, 코드 확인). 그래서 한 계정이 PENDING 주문 4석과 새 선택 4석, 합쳐 8석을 동시에 잡는다.
    [용어집](../glossary.md)은 이 값을 동시에 잡을 수 있는 좌석 수 상한으로 정의한다.
  - 결제가 없어 주문은 선점 시간 600초 뒤 만료되고, 같은 계정이 다시 잡을 수 있다.
  - 탈퇴하면 소셜 ID를 바꿔 지우므로(`MemberSocialAccount.java:66-68`, 코드 확인) 같은 소셜 계정으로 다시 로그인하면 새 회원이 된다.
    좌석 선택은 활성 회원인지 보지 않고(`SelectSeatUseCase`, 코드 확인) 주문 생성만 본다.
  - 앱·ALB·CloudFront 어디에도 요청 수 제한이 없다([CDN 계획](cdn-public-gets.md)). 누적 구매 한도도 없다.
- **풀 방향**
  - 정책을 먼저 정한다: 동시에 잡는 수의 한도인지 누적 구매 한도인지, 회차 단위인지 공연 단위인지.
  - 선택과 선점을 선택 스크립트에서 합쳐 센다(선점 표시가 회원별 선점 인덱스도 쓴다). Redis 키가 하나 는다.
  - 누적 한도는 한도 표에 `UPDATE … SET used = used + n WHERE used + n <= limit` 한 문장으로 둔다(ADR 0023과 같은 방식). 취소 때 되돌리는
    규칙이 필요하다.
  - 회원별 요청 수 제한(token bucket)이나 WAF 규칙. 다계정에는 약하고, 측정 요청과 구분해야 한다.
- **확인 방법**: 통합 테스트 "4석 주문 직후 5번째 좌석 선택이 E6001인가"(지금은 성공할 것으로 본다), "탈퇴 회원 토큰으로 좌석을 선택하면
  거절되는가".
- **기록**: 결제 확정과 만료·취소 경합 정책은 Issue #219에 있다. 탈퇴 회원의 access token이 만료 전까지 인증을 통과한다는 점과
  회원 활성을 다시 확인하는 곳은 [ADR 0009](../adr/0009-like-owns-write-and-status-usecases.md) 결정 3에 있다. 좌석 선택이 다시 확인하지
  않아 좌석을 묶는 데 쓰인다는 점과 한도 계산은 새 후보다.

### 과부하가 태스크 교체로 번지는 연쇄

- **범주**: 장애 대응. 깊이 5, 영향 5.
- **문제**
  - ALB 상태 확인(`/actuator/health/readiness`)이 일반 요청과 같은 Tomcat 커넥터·스레드를 쓴다(`management.server.port` 미설정,
    `application.yml`, 코드 확인). 스레드가 DB 연결을 기다리며 묶이면 상태 확인이 시간 안에 끝나지 못하고, 2회 실패하면
    (`ops/terraform/alb.tf:27`, 코드 확인) 태스크가 빠진다. 남은 태스크로 부하가 몰리고, 새 태스크는 기동에 약 152초가 걸린다
    ([수평 확장 결정](scale-out-decisions.md) D1-3).
  - 계층마다 시간 상한이 맞지 않는다. CloudFront 원본 응답 30초([CDN 계획](cdn-public-gets.md)), ALB 유휴 시간과 Hikari 연결 대기는
    설정하지 않은 기본값이고, PostgreSQL
    `statement_timeout`·`idle_in_transaction_session_timeout`과 JDBC socketTimeout은 저장소 어디에도 없다(코드 확인).
  - 처리하지 않은 예외는 일시적 과부하도 전부 500 `E500`과 ERROR 스택 로그가 된다(`GlobalExceptionHandler.java:144-147`, 코드 확인).
    503이나 `Retry-After`를 쓰는 곳은 없다.
- **풀 방향**
  - 관리 포트를 분리해 상태 확인 전용 커넥터를 둔다. 진짜 멈춤은 못 잡으므로 컨테이너 liveness 검사를 따로 둔다.
  - 일시적 장애 예외(연결 대기 초과, Redis 시간 초과)만 503과 `Retry-After`로 바꾸고 WARN과 표본 로그만 남긴다. gatling 판정 분류가 바뀐다.
  - 계층별 시간 예산을 정하고 앱 계정에 `statement_timeout`을 건다. 만료 청소·정리 작업 같은 긴 작업은 예외로 뺀다.
  - 비싼 경로에 동시 실행 상한을 둬 빨리 거절한다(load shedding). 대기열이 입장을 조절하므로 Core에도 필요한지부터 따진다.
- **확인 방법**: 로컬 compose에서 C보다 높은 부하를 2분 넣고 그동안 readiness를 1초마다 `curl -m 5`로 부른다. 운영 포화 실행 중
  `aws.applicationelb.un_healthy_host_count`와 ECS 서비스 이벤트를 본다.
- **기록**: 과부하 전용 오류 코드 `E6003`을 지울지는 Issue #354, 포화 중 CloudFront 502 원인은 gatling-test capacity-log P-059에 있다.
  상태 확인 경로와 시간 예산은 새 후보다.

### 실시간 좌석 화면: 스냅샷과 알림 사이의 틈

- **범주**: 정합성. 깊이 5, 영향 4.
- **문제**
  - 좌석 상태 비트 스냅샷은 1초 캐시라 최대 1초 전 값이고(`CacheConfig`, `SeatAvailabilityBitsReader.java:43`, 코드 확인), 알림은
    250ms씩 모아 보낸다(`SeatStatusRelay.java:61`, 코드 확인). 둘 다 순서 번호가 없다.
  - 스냅샷을 만든 뒤 구독하기 전까지 바뀐 좌석은 다음 변경 전까지 빈 좌석으로 보인다. 그 좌석을 고르면 409가 나고 재선택·재조회가 는다.
    03-3에서 사용자당 409는 200 u/s 0.20회에서 350 u/s 0.44회로 늘었다([사용자당 CPU](core-cpu-per-user.md)). 그중 옛 화면 몫은 추정이다.
  - relay 구독이 끊기면 그동안의 알림이 사라지고, FE는 재연결 때 좌석을 다시 조회하지 않아 화면을 새로 불러올 때까지 맞춰지지 않는다
    ([수평 확장 결정](scale-out-decisions.md) D2-1·D2-5). 끊김을 볼 지표도 없다.
- **풀 방향**
  - 회차별 순서 번호: 상태 Lua 안에서 같은 `{perf:N}` 키를 INCR하고 스냅샷과 알림에 싣는다. 클라이언트는 스냅샷 번호 이하 알림을
    버리고 번호가 비면 다시 조회한다. FE를 고칠 수 없으므로 새 경로에만 쓸 수 있다.
  - 빈 번호 수를 지표로 만들어 relay 끊김을 본다.
  - 인스턴스 메모리의 비트맵을 알림으로 바로 고치는 읽기 모델. 조회당 Redis·DB 호출이 없어지지만 알림 유실 때 값이 어긋난다.
- **확인 방법**: 로컬에서 선택 409가 날 때 그 좌석 선택 키의 남은 TTL로 "점유된 지 몇 ms"를 모은다. 1.25초 안쪽이 많으면 옛 화면 몫이다.
  부하 중 `CLIENT KILL TYPE pubsub`로 잃는 알림 수를 센다.
- **기록**: 점유 좌석 응답에 버전 값을 넣지 않기로 한 결정이 [사용자당 CPU](core-cpu-per-user.md) 2-6(쓰는 곳이 없다)에, 좌석마다
  버전 번호를 고르지 않은 까닭이 [수평 확장 결정](scale-out-decisions.md) D2(WebSocket 계약이 바뀐다)에 있다.

### WebSocket 알림 계층의 확장 한계

- **범주**: 성능. 깊이 4, 영향 4.
- **문제**
  - 보내기 스레드 4개가 세션 ID 해시로 세션을 나눠 차례로 쓰고, 스레드마다 대기열 상한이 없다(`SeatBatchBroadcaster.java:72,109`,
    `Executors.newSingleThreadExecutor`, 코드 확인). TCP 버퍼가 찬 클라이언트 하나가 같은 스레드의 다른 세션 전부를 멈춘다.
    Tomcat 블로킹 쓰기의 시간 제한은 확인하지 않았다.
  - 묶음 크기와 받는 사람 수가 둘 다 도착률에 비례해 전송량이 사용자 수의 제곱으로 는다. WebSocket 압축은 끈다(`WebSocketConfig`, 코드 확인).
  - 배포 때 내려간 태스크의 연결이 남은 태스크로 한꺼번에 재연결하고, 대수를 늘려도 오래 붙은 연결은 옮겨 가지 않는다. Tomcat
    `max-connections`와 컨테이너 파일 수 상한이 대당 동시 연결의 상한이다.
  - 03-3은 구독을 짧게 유지하므로(A2) 이 비용을 작게 잰다.
- **풀 방향**: 세션마다 최신 묶음 한 칸만 두고 비동기로 쓰기(밀린 묶음은 합침) / 묶음마다 변경분과 전체 비트맵 중 작은 쪽 보내기 /
  체류 시간을 늘린 시나리오와 "대당 동시 연결"을 수용량 문장에 넣기.
- **확인 방법**: 읽지 않는 원시 소켓 클라이언트 하나와 정상 클라이언트 N개로 같은 묶음의 도착 지연 분포를 본다. 구독 유지 시간을
  10·60·180초로 바꿔 사용자당 송신 바이트를 잰다.
- **기록**: 위험만 [좌석 묶음 알림](seat-batch-encode-once.md)에 있다. 측정과 대책은 새 후보다.

### 공연 상세·잔여석 읽기 경로: 측정 밖의 비용

- **범주**: 성능·데이터 증가. 깊이 5, 영향 4.
- **문제**
  - 공연 상세 한 번에 공연, 찜 수, 공연장, 출연자, 장르, 대표 회차 등급, 가격 요약, 회차 목록을 따로 읽고 캐시가 없다
    (`GetShowDetailUseCase.java:113-138`, 코드 확인).
  - `performances.show_id`에 인덱스가 없는데(`show/V1__create_show_schema.sql`, 코드 확인) 회차 목록과 대표 회차가 이 열로 거른다
    (`PerformanceRepository.java:16,19`).
  - 찜 수(`LikeRepository.countByLikeTypeAndTargetId`)는 유일 인덱스가 `(member_id, like_type, target_id)`라 맞는 인덱스가 없다
    (`like/V1__create_like_schema.sql:17`, 코드 확인). 상세와 찜 추가·해제·상태 조회마다 돈다.
  - `GET /api/v1/performances/**`는 인증 없이 열려 있고(`ApiSecurityConfig.java:66-73`, 코드 확인), `seats/availability`는 요청마다
    좌석 15,000개를 엔티티로 읽는다(`GetSeatAvailabilityUseCase.java:63`, 코드 확인).
  - seed가 찜을 만들지 않고 측정 시나리오는 03-3뿐이라 이 경로는 측정에 드러나지 않았다.
  - 상세의 판매 상태는 요청 시각으로 계산한다(`saleDisplayStatusAt(now)`, 코드 확인). 그래서 상세를 그냥 캐시하면 오픈 직후에도
    "판매 예정"이 보인다.
- **풀 방향**
  - 인덱스(`performances(show_id)`, `likes(like_type, target_id)`)를 더하고 상세 쿼리를 묶는다.
  - 시각과 무관한 부분만 캐시하고 판매 상태와 찜 수는 요청마다 계산한다. 또는 `max-age`를 "다음 판매 상태 경계까지 남은 초"로 정한다.
  - 잔여석은 1초 비트 스냅샷과 좌석별 등급 캐시로 계산한다.
  - 상세·목록의 쿼리 수를 Hibernate 통계로 테스트에 고정하고, 배경 트래픽에 상세·찜 요청을 넣는다.
- **확인 방법**: 가정 규모(찜 500만 행)로 데이터를 만든 뒤 `EXPLAIN (ANALYZE, BUFFERS)`.
- **기록**: [CDN 계획](cdn-public-gets.md) "하지 않은 것"에 목록·상세 캐시가 빠져 있고, 잔여석 API는 [사용자당 CPU](core-cpu-per-user.md)에
  "FE가 써서 남긴다"까지만 있다. 인덱스와 몰림 분석은 새 후보다.

### 주문 만료 청소 비용이 PENDING 수에 비례한다

- **범주**: DB 성능. 깊이 4, 영향 4.
- **문제**
  - 만료 조회는 `status = PENDING AND expires_at <= now AND id > cursor ORDER BY id`이고(`OrderRepository.java:45-54`, 코드 확인), 맞는
    인덱스는 `idx_orders_pending_id (id) WHERE status = 'PENDING'`뿐이다(booking V6, 코드 확인). `expires_at`은 표 행을 열어 거른다.
  - 100건을 채우지 못하는 마지막 묶음은 커서 뒤의 PENDING을 끝까지 읽는다. 순회마다 커서가 0에서 시작하고 인스턴스마다 5초에 한 번
    돈다(`ExpirePendingOrdersUseCase`, 코드 확인).
  - 결제가 없어 PENDING 수는 대략 "초당 주문 × 600"이다(초당 100건이면 약 6만 건).
- **풀 방향**: `(expires_at, id) WHERE status = 'PENDING'` 인덱스와 `(expires_at, id)` 커서(실패 건 건너뛰기를 다시 짠다) / 다음 순회를
  지난 순회의 마지막 위치부터 시작 / 청소를 한 대만 돌리기.
- **확인 방법**: PENDING 1만·5만·10만 건에서 `EXPLAIN (ANALYZE, BUFFERS)`로 필터에서 버린 행 수를 본다.
- **기록**: [만료 묶음 계획](order-expiration-batch.md)에 "더 없나 조회 비용은 작을 것, 미측정"으로 있다.

### 재시도와 동시 요청에 안전한 쓰기 API

- **범주**: 비즈니스 규칙·동시성. 깊이 4, 영향 4.
- **문제**
  - 주문 생성 응답을 잃고 다시 보내면 `E5004`만 오고 orderKey가 없다. 진행 중 주문을 찾는 API도 없어, 선점 시간 동안 그 주문을 찾지도
    취소하지도 못한다.
  - `E5004`는 종류와 상관없이 모든 무결성 위반을 덮는다(`CreateOrderUseCase.java:117-119`, 코드 확인). 길이 초과 같은 다른 위반도
    "진행 중 주문"으로 보인다.
  - 리프레시 토큰은 `getAndDelete` 한 번으로 회전한다(`RedisRefreshTokenStore.java:29`, 코드 확인). 같은 쿠키로 두 요청이 동시에 오면
    하나는 401을 받아, 여러 탭을 띄운 사용자가 오픈 정각에 로그아웃될 수 있다. FE가 재발급을 하나로 모으지 않는다는 것은 추정이다.
  - 찜 추가는 "이미 찜해도 성공"으로 문서화돼 있지만(`LikeController`) 동시 두 요청이면 409가 난다. 첫 소셜 로그인 동시 요청의
    유일 제약 위반도 처리하지 않는다.
- **풀 방향**: `E5004` 경로에서만 같은 회원·회차의 PENDING을 읽어 좌석 집합이 같으면 그 주문을 돌려준다 / 제약 이름이
  `uk_orders_pending_member_performance`일 때만 `E5004` / 리프레시 토큰에 짧은 유예 창과 토큰 계열(family) 폐기 / 찜은
  `INSERT … ON CONFLICT DO NOTHING`.
- **확인 방법**: 같은 요청을 latch로 동시에 두 번 보내는 통합 테스트(주문, 재발급, 찜).
- **기록**: 소셜 로그인 쪽은 [todo](../todo.md) "소셜 로그인 실패 처리"와 겹친다. 나머지는 새 후보다.

### 취소·만료 후처리의 이벤트 보관함 비용

- **범주**: 장애 대응·데이터 증가. 깊이 4, 영향 3.
- **문제**
  - `OrderTerminated`·`OrdersExpired`는 Spring Modulith event publication registry로 최소 한 번 전달한다.
  - 재처리는 인스턴스당 1분에 한 번, 100건 묶음이다(`EventPublicationMaintenance.java:35-38`, 코드 확인). Redis가 몇 분 끊기면 쌓인
    FAILED를 비우는 데 몇 시간이 걸릴 수 있다(추정). 오래된 FAILED가 재처리를 막는 문제는 Issue #333에 있다.
  - 완료 행 정리는 매일 03:00 KST cron이다(`EventPublicationMaintenance.java:30`, 코드 확인). 환경을 측정할 때만 켜면 거의 돌지 않아
    완료 행이 쌓이고, 돌면 모든 인스턴스가 같은 삭제를 한다.
  - status 인덱스 때문에 처리 중·완료 UPDATE가 HOT 갱신(인덱스를 건드리지 않는 갱신)이 되지 못한다. 2026-12-03 운영 측정에서는
    `event_publication` 자동 ANALYZE도 DB 부하에 잡혔다(gatling-test capacity-log P-062 근거 3).
- **풀 방향**: 먼저 취소·만료의 Redis 해제와 RELEASED 알림에 최소 한 번 전달이 필요한지 판단한다(만료는 선점 키가 `PXAT`로 같은
  시각에 풀린다). 필요 없으면 보관함을 걷어 낸다. 필요하면 정리를 작은 묶음으로 자주, status 인덱스를 미완료 행만 담는 부분 인덱스로 바꾼다.
- **확인 방법**: 로컬 부하 중 Redis를 30초 멈추고(`docker pause`) 이벤트 종류별 FAILED 수와 비워지는 시간을 기록한다.
  `select status, count(*) from event_publication group by 1`.
- **기록**: 재처리 정체는 Issue #333, 다중 인스턴스 중복 실행은 [수평 확장 결정](scale-out-decisions.md) D3-1에 있다.

### 큰 표 유지보수: 주문 500만 건과 RDS 메모리 1 GiB

- **범주**: DB·운영. 깊이 4, 영향 3.
- **문제**
  - 주문 상태 변경은 부분 인덱스의 조건 열을 바꾸므로 HOT 갱신이 되지 않는다. 기본 autovacuum 기준이면 죽은 행이 약 100만 건 쌓인 뒤에 돈다.
  - hold_key로 주문을 찾는 코드가 없는데(코드 확인) 주문마다 `uk_orders_hold_key`(booking V1:135)에 쓴다.
  - RDS `db.t4g.micro`는 여유 메모리 80~100MB에 swap을 쓰고, 주문 표(1.8GB)가 메모리에 다 들어가지 않는다(blog-drafts
    `learning-log.md` L-08).
  - `performance_seats`는 fillfactor 기본값이라 선점 UPDATE가 처음에는 HOT이 되지 않을 수 있다([ADR 0023](../adr/0023-seat-lease-is-guarded-by-db.md)
    "측정 전").
- **풀 방향**: 표별 autovacuum 설정 / 끝난 주문을 별도 표나 파티션으로 분리 / 쓰지 않는 유일 인덱스 정리 / fillfactor 85~90.
- **확인 방법**: 측정 전후 `pg_stat_user_tables`(n_tup_hot_upd, n_dead_tup), `pg_stat_user_indexes.idx_scan`, 인덱스 크기,
  `log_autovacuum_min_duration` 로그.

### Redis가 느리거나 비었을 때

- **범주**: 장애 대응. 깊이 4, 영향 3.
- **문제**
  - Redis 설정은 host뿐이라(`application.yml`, 코드 확인) Redisson 시간 초과·재시도가 기본값이다. Redis가 응답하지 않으면 좌석 선택,
    점유 조회, 주문의 본인 선택 확인이 몇 초씩 스레드를 잡고, Redis를 쓰지 않는 API까지 막힐 수 있다(추정).
  - Redis 데이터가 사라지면 살아 있는 PENDING 좌석이 선점 기한까지 빈 좌석으로 보인다. 그 좌석을 고른 주문은 DB 선점에서 실패해
    트랜잭션만 는다. 선점 표시를 되살리는 절차가 없다([ADR 0023](../adr/0023-seat-lease-is-guarded-by-db.md)은 DB 임대로 화면을
    고치지 않기로 했다).
- **풀 방향**: 시간 초과·재시도를 짧게 명시 / Redis 호출 경로에 동시 실행 상한 / 표시가 사라진 것을 감지하면 `held_until > now`인
  행으로 표시를 다시 쓴다(부분 인덱스 필요) / runbook으로 감수.
- **확인 방법**: 로컬 부하 중 `redis-cli DEBUG SLEEP 10`, `docker pause`, `FLUSHALL` 뒤 Tomcat 바쁜 스레드, Hikari 대기, `E6000` 비율,
  회복 시간을 잰다.

## 그 밖의 후보

| 후보 | 범주 | 깊이·영향 | 근거 |
| --- | --- | --- | --- |
| 10분 표시값 캐시(`sync = true`)가 만료되는 순간 주문 트랜잭션 안에서 다시 채워, 다른 주문이 연결을 쥔 채 기다린다 | 동시성 | 4·3 | `PendingOrderCreator.java:65-67`, `PerformanceSaleHeaderReader.java:50`, `VenueSeatReader.java:36`(코드 확인), gatling-test P-054 |
| Core와 Queue가 `JWT_SECRET`·`ADMISSION_TOKEN_SECRET_KEY` 대칭키를 공유하고, Redis 보안 그룹이 queue 태스크도 받으며 AUTH가 없다 | 보안 | 4·4 | [ECS 손 구성](ecs-manual-setup.md), `ops/terraform/security.tf:122-133`(코드 확인) |
| 리프레시 토큰 재사용 탐지·절대 수명·모든 기기 로그아웃이 없다. 회전마다 14일이 새로 시작한다 | 보안 | 4·3 | `RedisRefreshTokenStore`, `JWT_REFRESH_TOKEN_EXPIRATION_SECONDS`(코드 확인) |
| 소셜 로그인 1회용 코드가 브라우저에 묶이지 않는다(로그인 CSRF) | 보안 | 3·3 | `ExchangeOAuth2TokenUseCase`(코드 확인) |
| 대기열 모드가 null이거나 AUTO인데 대기열 시작 시각이 비면 대기열을 요구하지 않는다(fail-open) | 비즈니스 규칙 | 3·4 | `QueuePolicy.isRequiredAt`(코드 확인) |
| 진행 중 예매나 확정 티켓이 있어도 탈퇴할 수 있고, 막으려면 booking→security 의존과 순환이 생긴다(의존 역전 설계) | 비즈니스·모듈 경계 | 4·3 | `WithdrawCurrentMemberUseCase` |
| "인기순"이 seed 합성 조회수로 정렬되고 앱은 조회수를 쓰지 않는다. 실제 집계와 값이 바뀌는 정렬 키의 커서 안정성 | 비즈니스 규칙 | 4·3 | `ShowQuerydslRepository.java:405`(코드 확인), [ADR 0007](../adr/0007-show-sale-fields-are-display-only.md) |
| 공연 단위 배치도·등급은 대표 회차(가장 작은 ID) 기준인데 모든 회차가 같다는 가정을 검사하지 않는다(화면 가격과 결제 금액 불일치 가능) | 정합성 | 3·3 | `PerformanceRepository.java:19`(코드 확인), [ADR 0005](../adr/0005-performance-grade-price-ownership-and-payment-ticketing-modules.md) |
| 공연 포스터 108MB(376개)를 Core가 jar에서 캐시 헤더 없이 보낸다. KOPIS 직접 링크·포스터 이용 조건은 법률 확인이 필요하다 | 성능·비용 | 3·4 | `src/main/resources/static/api/images`(코드 확인), [CDN 계획](cdn-public-gets.md) |
| Core 기동 152초, 기동 중 `CREATE INDEX CONCURRENTLY`가 끊기면 INVALID 인덱스가 남는다 | 운영 | 4·4 | [수평 확장 결정](scale-out-decisions.md) D1-3, booking V6 |
| 주문 만료 지연, relay 대기열 적체, publication FAILED 건수에 알림이 없다 | 운영 | 3·3 | `ops/datadog/monitors` |
| RDS 백업 보존·삭제 보호가 Terraform 밖에 있고 복구 훈련 기록이 없다 | 운영 | 3·4 | `ops/terraform/rds.tf` |
| 선점 판정이 앱 시계(KST `LocalDateTime`)를 쓰고 시간 열이 `TIMESTAMP`다. 인스턴스 사이 시계 차이만큼 경계가 흔들린다 | 정합성 | 4·2 | `PendingOrderCreator` |
| "내 예매 내역" API와 회원별 주문 인덱스가 없다(FE는 쓰지 않음) | 비즈니스 | 4·3 | `OrderController`, booking V1·V2·V6 |
| 매진 뒤에도 좌석 선택이 Redis 거절 전에 DB를 먼저 읽는다 | 성능 | 2·3 | `SelectSeatUseCase.java:53,57`(코드 확인) |
| 선택 만료 알림이 `performanceSeatId` 하나 때문에 DB를 읽는다 | 성능 | 2·2 | `NotifyExpiredSelectionsUseCase` |
| 운영 Datadog 에이전트가 `agent:7`로 고정되지 않았고 dd-java-agent를 checksum 없이 받는다 | 운영·보안 | 2·3 | `ops/terraform/ecs.tf`, `Dockerfile` |
| 소셜 로그인 제공자 호출에 시간 제한이 없어 보인다(카카오 unlink만 있음) | 장애 대응 | 3·3 | `application.yml`(라이브러리 기본값 미확인) |
