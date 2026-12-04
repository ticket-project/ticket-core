# 운영 절차

배포·DB 적용·Redis 전환·관측·장애 조사의 절차를 적는다. 프로파일 설정 값은 `application*.yml`, 배포 절차의 실제
내용은 `.github/workflows/deploy.yml`이 원본이라 여기 옮기지 않는다.

## 프로파일

- **local**: PostgreSQL과 Redis는 `docker-compose-local.yml`로 띄운다. 접속 정보가 기본값과 다르면
  `SPRING_DATASOURCE_*`로 지정한다. 스키마는 운영과 같은 PostgreSQL migration으로 만든다. 초기 데이터는 기동
  때 넣지 않으므로 처음 한 번 `seedLocal`을 실행한다.
- **prod**: AWS RDS PostgreSQL. 초기 데이터는 기동 시 넣지 않는다. 테이블 생성(배포/Flyway)과 데이터 적재(`seedProd`)는 별개
  작업이다.

## AWS RDS PostgreSQL

자동화 검증 컨테이너(Testcontainers)와 `docker-compose-local.yml`은 PostgreSQL 18(`postgres:18`)을 쓴다. 운영 RDS의 실제
버전은 저장소에서 확인할 수 없으므로 RDS 콘솔이나 `SELECT version()`으로 확인하고, 메이저 버전이 다르면 자동화 검증
버전을 맞춘다.

운영 Core는 ECS 태스크로 뜬다. DB 접속 값의 원본은 태스크 정의 `ops/ecs/ticket-be.json`이다. `SPRING_PROFILES_ACTIVE`·
`SPRING_DATASOURCE_USERNAME`은 `environment`에 평문으로, `SPRING_DATASOURCE_URL`·`SPRING_DATASOURCE_PASSWORD`는 `secrets`로
SSM `/ticket/prod/core/*`에서 받는다. 실제 값은 SSM에만 있다. 인증서 파일은 마운트하지 않는다. DB 이름은 `ticket_core_db`다.

RDS는 공개 접속이 꺼져 있다. PC에서 붙을 때(`seedProd`, 조회)는 SSM 포트 포워딩으로 연다
([ops/terraform](../ops/terraform/README.md#운영-db에-접속하기)의 "운영 DB에 접속하기"). DB 계정에는 schema 생성·DDL 권한이 있어야 한다.

Oracle에서 RDS PostgreSQL로의 전환(데이터 이관 절차 포함)은 2026-10에 끝났다. 당시 절차는 git 이력에 있다.

## Admission token 검증

회차 판매 정책이 대기열을 요구하면(`queue_mode` `FORCE_ON`, 또는 `AUTO`이고 대기열 시작 시각부터 예매 마감까지) Core는
항상 admission token을 검증한다(`BookingEntryGuard`, `JwtAdmissionVerifier`). 검증만 끄는 설정은 없다. 대기열 없이 받아야
하는 비상시에는 그 회차의 `BOOKING_PERFORMANCE_SALES_POLICIES.queue_mode`를 `FORCE_OFF`로 바꾼다. 판매 정책 캐시가 1초라
서버마다 1초 안에 반영된다.

서명 secret(`ADMISSION_TOKEN_SECRET_KEY`)에는 기본값이 없어 값이 없으면 Core가 기동하지 않는다. 운영은
`ops/ecs/ticket-be.json`의 `secrets`(SSM)로 받고, 로컬은 `application-local.yml`의 로컬 전용 값, 테스트는
`src/test/resources/config/application.yml`의 값을 쓴다.

admission token의 서명 secret, issuer, audience는 Core와 `ticket-queue` 두 저장소 설정이 일치해야 한다. 한쪽만
바꾸면 검증 실패가 부하 문제가 아니라 설정 불일치로 발생한다.

Core는 주문 생성·취소·만료 시 Queue Server에 session 완료 요청을 보내지 않는다. Queue 입장 후 shopping
session은 Queue Server의 TTL로 만료되므로, 운영 중에는 Queue의 entered marker 수와 TTL 만료 추이를
관측한다. 조기 반환이나 동시 active session 상한은 별도 프로토콜 설계 후 도입한다.

## Redis 운영과 전환

- 운영 Redis는 ElastiCache Valkey 9.1, `maxmemory-policy=noeviction`이다(`ops/terraform/redis.tf`). 로컬·테스트는
  `redis:7.4-alpine`이라, Lua 스크립트나 새 Redis 명령을 바꿀 때는 Valkey 9.1에서도 같은지 확인한다.
- 운영 Redis에서 `KEYS`를 사용하지 않는다. 필요한 조회는 인덱스(Sorted Set 등)로 만든다.
- key 형식·인덱스 구조를 바꾸면 기존 key가 남아 있는 상태의 전환 절차(신규 요청 차단 후 TTL 이상 대기,
  `SCAN`으로 옛 key가 0개인지 확인, 배포, 재개 — 무중단이면 백필 또는 호환 조회)를 함께 설계한다.
- Redis 키 만료 알림(keyspace notification)은 쓰지 않는다. `notify-keyspace-events` 설정이 필요 없다. 주문 만료는
  DB 청소, 좌석 선택 만료 알림은 Redis 장부(`seat:select:expiry`)를 Worker가 꺼내 보낸다([예매 수명주기](core-booking-lifecycle.md#주문-만료와-좌석-선택-만료)).
- 좌석 상태 알림은 relay 채널 `seat:status:relay`로 모든 인스턴스에 나간다. 좌석 상태를 바꾸는 Lua 스크립트가 그
  자리에서 `PUBLISH`하므로, 스크립트를 바꿀 때 상태 변경·장부 등록·발행을 함께 검토한다.
- 좌석 선택 만료 장부는 회차 hash tag가 없는 전역 키다. Redis Cluster로 가기 전에 회차별 장부로 바꾼다.

## DB 마이그레이션 적용

운영 DB는 자동 DDL을 쓰지 않는다. 새 module 폴더를 처음 배포하거나 새 DB에 처음 적용하기 전에는 다음을 확인한다.

1. 운영 DB 백업 또는 복구 지점을 확보한다.
2. 애플리케이션 DB 계정이 `flyway_schema_history`(와 module별 `flyway_schema_history_{module}`) 테이블을 생성하고
   이후 DDL을 실행할 권한이 있는지 확인한다.
3. 기동 후 해당 이력 테이블에 version `0` baseline과 적용된 버전이 모두 `success`로 기록됐는지 확인한다
   (`SELECT version, success FROM flyway_schema_history_booking`).

배포 전 점검:

- booking V4(`uk_orders_pending_member_performance`)가 아직 적용되지 않은 DB라면 같은 회원·회차의 PENDING 주문이 둘 이상
  있는지 확인한다. 결과가 0건이어야 유일 인덱스가 만들어진다. 중복이 있으면 배포를 중단하고 주문·hold 상태를 확인해
  정리한다. migration에서 중복 행을 임의로 바꾸거나 삭제하지 않는다.

  ```sql
  SELECT member_id, performance_id, COUNT(*) FROM orders WHERE status = 'PENDING' GROUP BY member_id, performance_id HAVING COUNT(*) > 1;
  ```

- `SHOWS.venue_id`는 DB FK가 없어 존재하지 않는 Venue를 가리킬 수 있다. 단건 조회는 그런 row를 만나면 venue의
  not-found(404)를 내보내고 목록 조회만 표시값을 비우고 넘어간다. 배포 후에도 주기적으로 확인한다. 결과가 있으면
  애플리케이션 오류가 아니라 데이터 정합성 문제다 — 해당 Show의 `venue_id`를 바로잡거나 Venue 데이터를 복구한다.

  ```sql
  SELECT id FROM SHOWS WHERE venue_id NOT IN (SELECT id FROM VENUES);
  ```

PostgreSQL에서 migration이 실패한 뒤 재시도하기 전에는 실제 schema와 `flyway_schema_history`(module 소유라면
`flyway_schema_history_{module}`)를 함께 확인한다.

## 배포

`master` push는 `deploy.yml`이 CI(`ci.yml`)를 먼저 통과시킨 뒤, `deploy-ecs` job이 같은 커밋으로 jar를 다시 빌드해 이미지를 만들어
ECR에 커밋 태그로 올리고(CI 산출물로 jar를 넘기지 않는다. 비공개 저장소의 산출물 저장 한도 때문, 2026-11-20),
`ops/ecs/ticket-be.json`의 자리 표시(`<IMAGE>`, `<COMMIT>`, `<ACCOUNT_ID>`)를 채워 태스크 정의 새 버전을 등록한 뒤 ECS 서비스
`ticket-be`를 그 버전으로 바꾼다([스케일 아웃 결정](plans/scale-out-decisions.md) E-11). AWS 인증은 OIDC 역할 `ticket-core-deploy`
(`ops/terraform/github.tf`)이고 역할 ARN은 저장소 secret `AWS_ACCOUNT_ID`로 만든다. ECS가 꺼져 있으면(개수 0) 태스크 정의만
바꿔 두고 끝나고, 켜져 있으면 배포가 `COMPLETED`가 될 때까지 기다리며 회로 차단기가 직전 버전으로 되돌리면 job이 실패한다.
환경 변수·비밀값 이름·CPU·메모리를 바꿀 때는 `ops/ecs/ticket-be.json`을 고친다.

Core는 종료 신호를 받으면 처리 중인 요청을 최대 20초, 비동기 후처리를 최대 10초 마치고 내려간다(`application.yml`의
`spring.lifecycle`·`spring.task.execution.shutdown`). 그래서 ECS 태스크 정의의 `stopTimeout`(`ops/ecs/ticket-be.json`)과 ALB 대상 그룹
대기 시간(`deregistration_delay`, `ops/terraform/alb.tf`)을 40초로 둔다([스케일 아웃 결정](plans/scale-out-decisions.md) D4-1).

## Core 용량 관측

Core는 `/actuator/prometheus`에서 용량 판정에 필요한 메트릭을 노출한다. 부하 테스트 중에는 다음을 같은 시간축으로 본다.

- `http_server_requests_seconds_bucket/count`: URI·method·status별 처리량과 p95/p99. 칸(bucket)은 `application.yml`의
  `slo` 경계 10개뿐이라 p값은 그 경계 단위("250ms 이하")로 나온다. 자동 칸(`percentiles-histogram`)은 조합마다 약 68칸을
  만들어 `/actuator/prometheus`를 약 600KB로 키워서 껐다.
- `hikaricp_connections_active/pending/max/min`: DB connection pool 사용량과 대기(`min`은 `/actuator/prometheus`에만 있고 Datadog에는 안 간다)
- `tomcat_threads_busy_threads/current_threads/config_max_threads`: 요청 스레드 사용량과 상한(`current_threads`는 `/actuator/prometheus`에만 있다)
- `jvm_gc_pause_seconds`, `jvm_memory_used_bytes`, `process_cpu_usage`: JVM·CPU 포화 여부
- `executor_active_threads`, `executor_queued_tasks`: background worker 사용량과 적체. 좌석 상태 relay 전달
  executor(`seatStatusRelayExecutor`, 단일 스레드·큐 상한 없음)는 `name` 태그로 구분한다.
- `booking_order_expiration_delay_seconds`, `booking_order_expiration_failures_total`: 주문 만료 시각 뒤 청소가
  잡기까지와 미룬 건수. `booking_seat_selection_expiration_delay_seconds`: 좌석 선택 만료 시각 뒤 장부에서 꺼내기까지.
  임계값은 부하 측정 뒤에 정한다.

**주문 커밋 후 이벤트 리스너(`BookingEventListeners`)는 `taskExecutor`(`task-*` 스레드)에서 돈다.** 앱이 좌석 알림용
`ThreadPoolTaskExecutor` 빈(`SeatStatusRelayConfig`)을 두므로 Spring Boot 기본 비동기 executor가 만들어지지 않아,
`AsyncTaskExecutorConfig`가 `@Async`용 `taskExecutor`를 Boot builder로 만든다. 스레드 수·대기열·종료 대기는
`spring.task.execution.*`(기본 8스레드, 대기열 상한 없음)를 따른다. 이 스레드는 요청과 같은 Hikari 풀에서 연결을 빌린다.
적체는 `executor_queued_tasks{name="taskExecutor"}`와 `EVENT_PUBLICATION`의 `status`가 `PUBLISHED`·`PROCESSING`인 건수로
본다. 취소 뒤 Redis 선점 해제가 이 경로라, 적체가 쌓이면 취소한 좌석이 그만큼 늦게 빈 좌석으로 보이고 취소·만료의 RELEASED 알림도
늦다. 주문 생성 뒤 선점 표시는 요청 스레드가 커밋 뒤 바로 쓰므로(ADR 0026) 이 적체와 상관없다. 표시가 늦거나 빠져도 주문자의 선택 키가
남은 선택 TTL(최대 5분) 동안 그 좌석을 점유로 보이게 한다. 롤링 배포 중 앞 버전이 남긴 `OrderCreated` publication만 이 경로로 비운다.

**로컬 캐시(Caffeine)는 값을 늦게 반영한다.** 캐시 이름·유지 시간·상한의 원본은 `CacheConfig`와 `CacheNames`다.

| 캐시 | 담는 값 | 유지 시간 | 상한 | 반영 지연 |
| --- | --- | --- | --- | --- |
| `salesPolicy` | booking 회차 판매 정책(`PerformanceSaleFinder`) | 쓴 뒤 1초 | 1,000개 | 판매 기간·대기열 정책 변경이 서버마다 최대 1초 늦다 |
| `performanceDisplay` | show 회차 표시값: 공연·회차, 공연장 이름, 회차 시작 시각, 등급(`PerformanceSaleHeaderReader`) | 쓴 뒤 10분 | 1,000개 | 주문 표시값, 잔여석 조회와 회차 seat-map의 등급 정보에 최대 10분 옛 값이 남는다 |
| `venueSeats` | venue 공연장 좌석 전체(`VenueSeatReader`) | 쓴 뒤 10분 | 좌석 60,000개(무게) | 공연장에 더한 좌석의 주문이 최대 10분 실패한다 |
| (`ShowSeatMapBody` 안) | booking 공연 좌석 배치도 응답 본문, 좌석 상태 없음 | 10분 지나면 옛 값을 주며 뒤에서 새로 만듦, 1시간 안 보면 버림 | 10개 | 등급 이름·가격·좌표 변경이 화면에 10분 남짓 늦다 |
| `performanceSeatIds` | booking 회차 판매 편성 좌석 ID(`PerformanceSeatIdsReader`) | 쓴 뒤 10분 | 좌석 150,000개(무게) | 편성에 더한 좌석이 좌석 상태 응답에 최대 10분 없다 |
| `seatAvailabilityBits` | booking 회차 좌석 가용 비트(`SeatAvailabilityBitsReader`) | 쓴 뒤 1초 | 64개 | 좌석 화면 표시가 최대 1초 늦다. 판정에는 쓰지 않는다 |
| `occupiedSeats` | booking 회차 점유 좌석 번호 목록(`OccupiedSeatsReader`) | 쓴 뒤 1초 | 64개 | 좌석 화면 표시가 최대 1초 늦다. 판정에는 쓰지 않는다 |
| `showVenueLayout` | show 공연장 이름·좌석 그림 크기(`GetShowVenueLayoutUseCase`) | 쓴 뒤 10분 | 100개 | 화면에 최대 10분 옛 값이 보인다 |

모든 캐시가 `recordStats()`를 켰지만 `/actuator/prometheus`에 `cache_*` 지표가 나오는지는 실행으로 확인하지 않았다.
`sync = true` 캐시는 적재를 기다리는 요청이 연결을 쥔 채 적재 요청의 연결을 막으면 Core가 멈춘다(운영 60 u/s에서 3분 넘게,
gatling-test capacity-log P-022). 그래서 판매 정책 캐시는 트랜잭션 안·밖 양쪽에서 불려 `sync`를 두지 않는다(`PerformanceSaleFinder`).
`sync = true`인 캐시는 한쪽에서만 부른다 — `occupiedSeats`·`performanceSeatIds`·`seatAvailabilityBits`·`showVenueLayout`은 트랜잭션
밖, `performanceDisplay`·`venueSeats`는 적재가 부른 쪽 연결을 쓰도록 트랜잭션 안. 새 `sync = true` 캐시도 이 규칙을 지키고,
캐시가 붙은 경로에서 Hikari pending이 길게 이어지면 이 경합을 먼저 의심한다.

모든 메트릭에는 `service`, `environment`, `version` 태그가 붙는다. 운영 task에는 `DD_SERVICE=ticket-be`,
`DD_ENV=prod`, `DD_VERSION=<배포버전>`을 동일하게 주입해야 task별 비교와 배포 전후 비교가 가능하다. 운영은 `ticket-be`이고,
`DD_SERVICE`가 없을 때의 기본값(`application.yml`)도 `ticket-be`다.

**Datadog에는 읽는 지표와 추적만 보낸다**(2026-11-19, [진행 계획](plans/core-cpu-ab-plan.md) D4). 에이전트는 `/actuator/prometheus`
전체가 아니라 `ops/ecs/ticket-be.json`의 `includedNames`에 적은 이름만 15초마다 가져간다(대시보드·알림, GC 분석).
Datadog에 무엇이 가는지는 이 목록이 원본이고, 위 관측 목록과 다를 수 있다. Datadog에서 새 지표를 보려면 그 목록에 더한다. 부하 측정 도구는 따로 전체를 읽는다. WebSocket 메시지마다 남던 추적(span)은
`DD_TRACE_WEBSOCKET_MESSAGES_ENABLED=false`로 끄고, 진행 중 요청 타이머(`http_server_requests_active_seconds`)는 만들지 않는다.

**운영 프로파일러는 CPU 표본과 메모리 할당만 켠다**(2026-11-18 결정, `ops/ecs/ticket-be.json`). 어느 코드가 CPU를 쓰고
메모리를 만드는지는 지표·트레이스로 알 수 없다. 트레이스 시간은 DB·연결·CPU 차례 기다림이 섞여, 운영 03-3에서 같은 구간 Core CPU의
약 다섯 배였다(gatling-test capacity-log 2026-11-18). Datadog 프로파일러 화면의 CPU 플레임 그래프와 엔드포인트 보기로 본다.

| 변수 | 값 | 이유 |
| --- | --- | --- |
| `DD_PROFILING_ENABLED` | `true` | 프로파일러 켜기 |
| `DD_PROFILING_DDPROF_CPU_ENABLED` | `true` | CPU 표본. 가장 가볍다 |
| `DD_PROFILING_DDPROF_ALLOC_ENABLED` | `true` | 메모리를 만드는 코드. 사용자당 할당(약 1.5~1.8MB)과 GC의 원인을 본다 |
| `DD_PROFILING_DDPROF_WALL_ENABLED` | `false` | 기다림 포함 표본. 스레드 수에 비례해 무겁고, 기다림은 트레이스로 본다 |
| `DD_PROFILING_HEAP_ENABLED` | `false` | 살아 있는 힙(누수 찾기). 누수 증상이 없다 |

2026-11-03에는 모든 기록을 켠 프로파일러가 2 vCPU 서버에서 사용자당 CPU를 약 35% 늘려 껐다(capacity-log 2026-11-03).
위 설정은 같은 부하에서 사용자당 CPU를 약 10% 늘린다(gatling-test capacity-log P-041). 그래도 수용량 측정은 켠 채로 한다
(사용자 결정 2026-11-19). 측정 숫자는 프로파일러를 켠 실행과 끈 실행끼리 섞어 비교하지 않는다. 끄려면 `DD_PROFILING_ENABLED`를 `false`로 바꿔 배포한다.

```promql
histogram_quantile(0.99, sum by (le, uri, method) (rate(http_server_requests_seconds_bucket{service="ticket-be"}[1m])))
sum(rate(http_server_requests_seconds_count{service="ticket-be",status=~"5.."}[1m]))
max(hikaricp_connections_pending{service="ticket-be"})
max(tomcat_threads_busy_threads{service="ticket-be"}) / max(tomcat_threads_config_max_threads{service="ticket-be"})
```

Hikari pending이 0보다 커지면 요청이 DB 연결을 빌리지 못하고 기다리는 상태다. pending이 0이어도 이미 빌린 연결이 DB lock에서
멈출 수 있으므로 DB wait를 별도로 확인한다. 좌석 상태 relay 전달 executor는 단일 스레드에 큐 상한이 없어
포화 경고 없이 알림이 메모리에 쌓인다. queued 값이 줄지 않고 계속 늘면 전달이 발행을 따라가지 못하는 것이다. 이벤트 후속 처리가 누락되거나 실패해도
`EventPublicationMaintenance`가 주기적으로 재처리해 복구하지만, backlog가 해소되기 전에는 다음 부하를 넣지 않는다.

DB lock wait는 Actuator만으로 볼 수 없다. Datadog DBM 또는 `pg_monitor` 권한이 있는 별도 관측 계정에서 다음 정보를
수집한다. 다른 세션 조회 권한은 애플리케이션 계정에 추가하지 말고 관측 전용 계정에만 부여한다.

```sql
SELECT count(*) AS blocked_sessions FROM pg_stat_activity WHERE cardinality(pg_blocking_pids(pid)) > 0;

SELECT wait_event_type, wait_event, count(*) AS waiting_sessions, max(now() - query_start) AS oldest_query_age
FROM pg_stat_activity
WHERE state = 'active' AND wait_event_type IS NOT NULL
GROUP BY wait_event_type, wait_event
ORDER BY waiting_sessions DESC;
```

## 이벤트 publication 조사와 재처리

재시도 횟수 상한(`EventPublicationMaintenance`)을 넘긴 `ERROR` 로그와 `EVENT_PUBLICATION`의 `COMPLETION_ATTEMPTS`가 상한을
넘은 건을 감시한다. 완료된 publication도 `COMPLETED` 상태와 완료 시각으로 30일 동안 같은 표에 남는다(`completion-mode: update`,
ADR 0025). `EVENT_PUBLICATION_ARCHIVE`에는 그 전 기록만 있다. `event_type`·`serialized_event`의
`orderId`/`holdKey`를 주문·좌석 상태와 대조해 코드 오류와 Redis 장애를 조사한다. 과거 장애를 조사할 때는 당시 스키마의
publication 저장 실패를 먼저 확인한다. 기존 payload가 잘려 저장됐을 가능성은 별도 데이터 근거가 필요한 가설이다.

원인이 해소되기 전에는 재처리를 강행하지 않는다. 이 저장소에는 재처리 전용 endpoint가 없다. DB 직접 수정 또는 임시 운영
스크립트가 필요할 수 있으나 검증된 자동 복구 절차로 제공하지 않는다. 적용 전 대상 publication과 현재 주문·hold 상태,
백업·재시도·중복 처리 영향을 확인하고 운영 절차를 별도로 승인받는다.

**이벤트 클래스를 지우거나 옮기거나 필드를 바꿀 때는 미완료 publication부터 본다.** Modulith는 `event_type`에 클래스
이름을 저장하고 읽을 때 그 클래스(`Class<?>`)로 되살린다. 클래스를 찾지 못하면 Hibernate가 조회 전체를 실패시켜, 한 행
때문에 모든 재처리가 멈춘다. 필드가 바뀌면 남은 `serialized_event`를 새 클래스로 읽지 못한다. 배포 전에 운영
`EVENT_PUBLICATION`에서 그 `event_type`의 미완료 행을 세고, 있으면 처리가 끝나기를 기다리거나 정리 migration을 같이 넣는다.

## 인증·인가 변경 시

공개 API 노출 여부와 토큰 만료/재발급 흐름을 함께 확인한다.
