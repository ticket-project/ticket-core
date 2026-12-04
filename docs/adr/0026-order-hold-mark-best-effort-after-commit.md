# ADR 0026: 주문 생성 뒤 Redis 선점 표시는 커밋 뒤 요청 스레드가 한 번 쓰고, 실패는 로그로만 남긴다

## 상태

채택

2026-12-04에 정했다. [ADR 0025](0025-order-hold-mark-via-event-publication.md)의 결정 1(주문 저장 트랜잭션에서 `OrderCreated` 발행)과
결정 2(비동기 listener가 표시를 쓰고, 실패하면 publication 재처리가 다시 씀)를 대체한다. 같은 ADR의 결정 3(표시가 DB 선점 기한과 같은 절대
시각에 풀림), 결정 4(`completion-mode: update`와 `event_publication(status)` 인덱스), 결정 5(`taskExecutor`)는 그대로다. 주문 취소·만료
후처리(`OrderTerminated`·`OrdersExpired`)가 계속 쓴다.

## 배경

- ADR 0025 배포 뒤 운영 측정(2026-12-03, gatling-test `docs/capacity-log/2026-12-03-prod-ecs-core2-adr0025.md`의 P-062,
  [측정 기록 색인](https://github.com/ticket-project/gatling-test/blob/master/docs/capacity-log/README.md))에서 30초 수용량이 500 u/s(2026-11-23,
  ADR 0024 구조, Core `9a6dc86f`)에서 440 u/s 미만으로 내려갔다.
- 원인은 DB 연결 대여였다. 370 u/s에서 사용자당 대여가 2.78회에서 4.61회로 늘었고, 늘어난 1.83회는 사용자당 주문 0.89건 × 2와 맞는다. Spring
  Modulith는 publication INSERT(주문 트랜잭션 안) 뒤에 처리 중 UPDATE와 완료 UPDATE를 각자 연결을 빌려 커밋한다. 450 u/s에서 사용자당 연결을 쥔
  시간 합은 16.85ms에서 44.12ms가 됐다. 연결 20개(태스크 2개 × Hikari 10)가 1초에 줄 수 있는 시간의 38%에서 99%다.
- DB에서는 `COMMIT`이 SQL별 대기 1위였고, 370·450 u/s 첫 실행에서는 그 대기의 대부분이 WAL 기록 대기(`LWLock:WALWrite`·`IO:WalSync`)였다.
  행 잠금 대기(`Lock:*`)는 대기 상위에 없었다(같은 일지 P-062의 "근거 3, DB 대기", RDS Performance Insights). 보관함 문장 자체는 작지만 처리 중
  UPDATE와 완료 UPDATE가 각자 커밋해 주문마다 커밋이 둘 늘고, 그 커밋이 WAL 기록 대기를 키운 것으로 본다(추정: ADR 0024 구조로 잰 날의 같은
  지표는 보관 기간이 지나 비교하지 못했다). 주문마다 INSERT·UPDATE되는 `event_publication`에는 자동 ANALYZE도 돌았다.
- 처리 중 UPDATE는 `completion-mode`와 상관없다. listener를 부르기 전에 publication을 처리 중으로 바꾸고, `completion-mode`는 끝난 뒤의
  처리(UPDATE·DELETE·archive)만 정한다(Spring Modulith 문서 "Working with Application Events"의 Event Publication Lifecycle).

## 표시에 최소 한 번 전달이 필요한가

ADR 0025가 이 비용을 낸 이유는 표시를 최소 한 번 전달하기 위해서였다. 네 쪽에서 다시 봤다.

- **쓰임.** 선점 표시(선점 키·점유 인덱스)는 판정하지 않는다. 판매 판정은 주문 트랜잭션의 DB 선점(`performance_seats.held_by_hold_key`·
  `held_until`을 적는 `UPDATE ... RETURNING`) 한 곳이다([ADR 0023](0023-seat-lease-is-guarded-by-db.md)·[0024](0024-order-holds-seats-in-db-redis-marks-after-commit.md)).
  표시는 남이 그 좌석을 선택하지 못하게 하고 화면에 점유로 보여 주며, DB 선점 기한에 `PXAT`로 스스로 풀린다.
- **빠졌을 때 영향.** 주문자의 선택 키가 남은 선택 TTL(최대 5분) 동안 좌석을 점유로 보이게 한다. 그 뒤 결제나 선점 기한(seed 정책 10분)까지
  좌석이 비어 보이고, 그때 고른 사람은 선택은 되지만 주문에서 `E6000`을 받는다. 중복 판매는 없다.
- **얼마나 자주 빠지나.** 같은 요청에서 선택 확인 읽기가 성공한 뒤 몇 ms 안에 Redis가 실패하거나, 커밋과 표시 사이에 프로세스가 죽을 때만
  빠진다. 드물다고 본다(추정, 운영에서 센 값이 없다). 앞의 경우는 아래 결정 3의 WARN 로그로 센다. 뒤의 경우는 로그가 남지 않는다.
- **보장의 비용과 구멍.** 비용은 모든 주문이 내는 DB 문장 셋과 연결 대여 둘이다(배경). 보장에도 구멍이 있다. 서버가 처리 중에 멈추면 publication은
  `staleness.processing: 10m` 뒤에야 FAILED가 되어 재처리된다. 그때는 10분 선점 기한이 이미 지나 `markHeld`가 아무것도 쓰지 않는다. 보장이
  실제로 메우는 것은 Redis 일시 실패 뒤 1분 안의 재처리다.

표시는 최소 한 번 전달이 필요 없다고 판단했다. 놓쳐도 판매는 틀리지 않고 화면만 선점 기한까지 덜 정확하며, 놓치는 일은 드물다. 그 보장의 비용은 모든
주문이 낸다.

## 검토한 안

| 안 | 내용 | 판단 |
| --- | --- | --- |
| A | 그대로 둔다(ADR 0025) | 수용량 약 12% 이상(500 → 440 미만)을 모든 주문이 낸다 |
| B | Hikari 풀이나 태스크 자원을 키운다 | 대여 횟수는 그대로다. CPU도 함께 포화에 가까워(P-062) 효과가 작을 수 있고, RDS 연결 상한(`max_connections` 79)과 비용이 걸린다 |
| C | `completion-mode: delete` | 완료 UPDATE가 DELETE로 바뀔 뿐 처리 중 UPDATE가 남아 대여 횟수가 같다. 처리 이력도 잃는다 |
| D | 보관함을 두고 listener를 동기로(커밋 뒤 같은 스레드) | 보관함 문장 셋이 그대로이고 응답 시간에 들어간다(ADR 0025 안 C) |
| E | 화면(점유 조회)이 DB의 결제 전 선점도 읽는다 | 표시가 빠져도 맞게 보이지만 점유 조회마다 DB를 읽는다. 조회·인덱스와 DB 부담을 새로 재야 한다(ADR 0025 안 B) |
| F | 보관함 갱신을 묶는 outbox를 직접 만든다 | 대여 횟수를 크게 줄이지만 Modulith 밖의 코드와 운영 절차가 생긴다. 표시에 필요 없는 보장을 위한 것이다 |
| G | registry에 남기지 않는 listener(보장 없는 비동기, 또는 커밋 뒤 동기) | 보관함 문장은 없어진다. 기본값은 모든 `@TransactionalEventListener`가 registry에 남으므로 `spring.modulith.events.registry-trigger-annotation`으로 빼야 하는데, 2.1.1은 뺀 listener도 완료 기록을 시도하는 결함이 있다([spring-modulith#1903](https://github.com/spring-projects/spring-modulith/issues/1903), 수정은 2.1.x로 백포트됐고 이슈에서는 2.1.2-SNAPSHOT으로 확인했다). Modulith를 올려야 하고, 비동기면 응답 뒤 표시까지의 틈과 executor 적체가 남는다. 동기면 직접 호출과 같은 일에 이벤트 한 단계를 더 둔다 |
| **H** | **커밋 뒤 요청 스레드가 한 번 직접 표시하고, 실패는 로그만 남긴다** | **채택** |

## 결정

1. **주문 생성은 `OrderCreated`를 발행하지 않는다.** `PendingOrderCreator`는 주문 key와 선점한 좌석(판매 좌석 id, 물리 좌석 id, 좌석 번호순)을
   값으로 돌려준다.
2. **커밋 뒤 요청 스레드가 `HoldStore.markHeld`를 한 번 부른다.** 기한은 DB 선점 기한을 앱 시계의 시간대로 바꾼 절대 시각이다(ADR 0025 결정 3).
   `CreateOrderUseCase`는 트랜잭션을 열지 않는다. 기한이 이미 지나 쓰지 않았으면 DEBUG 로그만 남긴다.
3. **실패하면 WARN 로그 `주문 생성 뒤 선점 표시에 실패했습니다. holdKey=…`만 남기고 주문은 성공으로 답한다.** 이 로그가 표시 누락을 세는
   기준이다. ADR 0024 구조에서 같은 자리에 쓰던 로그와 문구가 같아 두 기간을 한 조건으로 센다.
4. **`OrderCreated` 클래스, 그 listener와 listener id는 남긴다.** 롤링 배포 중 앞 버전 태스크는 계속 발행하고, 실패한 publication은 재처리되므로
   새 버전에도 listener가 있어야 비워진다. 미완료 `OrderCreated` publication이 남지 않은 것을 확인한 뒤 다음 배포에서 함께 지운다.

## 결과

- 표시가 빠진 좌석은 남은 선택 TTL(최대 5분) 동안 점유로 보였다가 결제나 선점 기한까지 비어 보인다. 그 사이 그 좌석을 고른 사람은 주문에서 `E6000`을
  받는다. 중복 판매는 없다.
- 주문마다 표시를 썼다는 기록이 남지 않는다. 남는 것은 실패 WARN 로그뿐이고, 커밋과 표시 사이에 프로세스가 죽은 경우는 로그도 없다.
- 빠진 표시와 HELD 알림은 다시 보내지 않는다.
- 주문 응답에 Redis 왕복 한 번(표시 스크립트)이 다시 들어간다. 대신 주문마다 DB 문장 셋과 연결 대여 둘이 빠진다. 수용량은 운영 측정으로 다시 확인한다.
- 응답 전에 표시가 끝나므로, 응답 직후 다른 사용자 화면에서도 그 좌석이 선점으로 보이고 주문자의 선택은 정리돼 있다.
- 새 주문에서는 표시와 취소 해제의 순서 경쟁이 사실상 없어진다. 표시 스크립트는 선점 키를 조건 없이 쓰고, 해제 스크립트는 같은 holdKey가 남아 있을
  때만 지운다. 그래서 ADR 0025에서 listener가 늦게 돌거나 재처리되어 해제 뒤에 표시를 쓰면, 빈 좌석이 선점 기한까지 점유로 보이고 그 좌석의 선택이
  `E6000`으로 막혔다. 이제 주문자가 응답으로 주문 key를 받기 전에 표시가 끝나므로, 해제가 표시를 앞설 틈은 커밋과 표시 사이 몇 ms뿐이다. 남은
  `OrderCreated` publication을 비우는 동안에는 같은 경쟁이 남는다.
- 표시는 요청 안에서 끝나므로 서버를 내릴 때 요청과 함께 마무리된다. ADR 0025에서는 `taskExecutor`에 쌓인 표시 작업을 최대 10초
  (`spring.task.execution.shutdown.await-termination-period`) 기다리고, 그 안에 끝나지 못한 publication은 staleness 기한 뒤에 재처리됐다.
- Redis 장애 동안 표시 실패가 publication으로 쌓이지 않는다. ADR 0025에서는 장애 동안 주문마다 FAILED publication이 생기고, 재처리는 1분마다 최대
  100건(동시 4건, `EventPublicationMaintenance`)이라 같은 재처리를 쓰는 취소·만료 후처리(`OrderTerminated`·`OrdersExpired`)가 늦어질 수
  있었다(추정: 재처리 순서는 확인하지 않았고 지연도 재지 않았다).
- 지우는 일은 두 번째 배포로 미룬다. 이번 배포 뒤 `select count(*) from event_publication where event_type = 'com.ticket.booking.OrderCreated'
  and completion_date is null`이 0인지 확인하고 `OrderCreated`, `BookingEventListeners.on(OrderCreated)`, `ORDER_CREATED_LISTENER_ID`를
  지운다. 0이 아니면 그 행부터 정리한다. 클래스를 지운 뒤 미완료 행이 남으면 재처리 조회가 클래스 로딩에서 실패할 수 있다
  ([예매 수명주기](../core-booking-lifecycle.md#이벤트-재시도와-누락-복구)). 남은 행은 선점 기한이 지난 주문이라 표시할 것이 없다.
