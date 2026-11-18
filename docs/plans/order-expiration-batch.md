# 주문 만료 청소를 묶음으로 바꾸기

상태: D1~D4 정함(2026-11-18), D1·D2 구현함(2026-11-18, `perf/order-expiration-batch`). 운영 측정 전이다. 코드 위치는 master `4645880e` 기준이다.
주문 만료 스케줄러의 문제를 모두 찾은 뒤(2026-11-18) 성능·규모 문제(B)부터 한 결정씩 사용자가 정했다.

## 쉬운 말 요약

- 만료 청소는 5초마다 돌며 만료된 PENDING 주문을 **한 건씩** 잡아 `EXPIRED`로 바꾸고 커밋한다. 한 건에 DB를 약 5번
  오간다. 운영에서 Core 1대가 초당 약 130건을 치웠다(대략치, 아래 근거).
- 그래서 **100건씩 묶어** 잡고, 한 번에 바꾸고, 한 번 커밋한다(D1).
- 묶음 중 한 건이라도 커밋에서 실패하면 묶음을 되돌리고 같은 범위를 한 건씩 다시 처리한다(D2). 한 건 처리는
  커밋 전에 `flush()`해서 실패한 주문을 건너뛴다. 이것으로 "커밋 실패 주문 하나에 청소 전체가 멈추는 문제"(todo R3)도 풀린다.
- 조회는 지금 인덱스(V6)와 id 순서를 그대로 쓴다(D3).
- 만료 뒤 주문마다 도는 후처리(Redis 선점 해제·RELEASED 알림)는 그대로 둔다. 청소가 빨라지면 후처리가 한꺼번에 몰릴 수
  있으므로 D1·D2 뒤 측정에서 보고 정한다(D4).

## 1. 지금 흐름

1. `ExpirePendingOrdersUseCase.execute()`가 `@Scheduled(fixedDelay=5000)`로 돈다. 순회 시작 시각 `now`를 한 번 정하고
   커서 0부터 `ExpireOrderUseCase.expireNext(now, cursor)`를 반복한다.
2. `expireNext`는 트랜잭션 하나에서 `OrderRepository.findNextExpirableForUpdateSkipLocked`로
   `status=PENDING AND expires_at<=now AND id>cursor ORDER BY id LIMIT 1 FOR NO KEY UPDATE SKIP LOCKED` 한 건을 잡고,
   `OrderTerminationService.expire`로 `order.expire(now)` 뒤 `OrderTerminated`를 발행한다. 주문 좌석은 이때 지연 로딩된다.
3. 커밋 때 주문 UPDATE와 `event_publication` INSERT가 나간다. 커밋 뒤 비동기 리스너
   `BookingEventListeners.on(OrderTerminated)`가 Redis 선점을 지우고 RELEASED를 보낸다.

한 건에 조회·좌석 조회·UPDATE·INSERT·커밋으로 약 5번 오간다.

## 2. 찾은 문제

| # | 문제 | 처리 |
| --- | --- | --- |
| A1 | 커밋에서 실패하는 주문(예: `serialized_event` 4000자 초과)이 있으면 순회가 `break`하고 다음 순회도 커서 0부터 같은 주문에서 멈춘다 | D2로 해결(todo R3) |
| A2 | 청소가 밀리면 같은 회원은 그 회차를 다시 주문하지 못하고(`E5004`), 다른 사용자 화면에는 좌석이 선점으로 남는다. yml 주석의 "간격은 정확성과 무관"은 틀렸다 | D1로 밀림을 줄인다. 주석은 구현 때 고친다 |
| B3 | 한 건씩, 한 건에 약 5번 오감, 스레드 하나 | D1 |
| B4 | 순회 끝 "더 없나?" 조회가 커서 뒤 남은 PENDING을 `expires_at` 필터로 훑는다(추정, 미측정) | D3, 측정에서 보이면 다시 본다 |
| B5 | 상태를 매개변수로 넘겨 generic plan이 되면 부분 인덱스를 못 쓴다 | 다른 세션에서 다룬다(`docs/generic-plan-partial-index` 브랜치). D1 쿼리도 상태는 매개변수로 둔다 |
| C6 | `@Scheduled` 작업이 스케줄러를 같이 쓴다 | todo "스케줄 작업이 WebSocket 브로커 스케줄러에서 돈다(B2)"가 다룬다 |
| C7 | 만료 지연 지표가 순회 시작 시각 기준이라 긴 순회에서 작게 찍힌다 | 미정 |
| C8 | 계속 실패하는 주문을 5초마다 다시 시도하며 ERROR 로그만 남고 알림이 없다 | 미정 |

## 3. 결정

### D1. 100건씩 JPA로 묶는다(A안)

- `FOR NO KEY UPDATE SKIP LOCKED`로 만료 주문을 최대 100건 잡는다. 지금 메서드처럼 `@Lock(PESSIMISTIC_WRITE)`와
  lock timeout `-2`를 쓰고 `findTop100...`으로 개수만 바꾼다. 상태는 매개변수로 둔다(B5는 다른 세션).
- 잡은 주문의 좌석은 IN 조회 한 번으로 읽는다(`Order.orderSeats`에 `@BatchSize(size = 100)`).
- 각 주문에 `order.expire(now)`와 `OrderTerminated` 발행을 하고 한 번 커밋한다.
- `hibernate.jdbc.batch_size: 100`을 켠다. 주문 UPDATE와 `event_publication` INSERT(UUID id)가 묶여 나간다.
  `Order`·`OrderSeat`의 INSERT는 IDENTITY id라 원래 묶이지 않으므로 주문 생성에는 영향이 없다.
- 100은 설정값이 아니라 상수다. 바꿀 근거가 생기면 그때 설정으로 뺀다.
- 기대: 100건에 약 5번 오감(조회·좌석 조회·UPDATE 묶음·INSERT 묶음·커밋). 실제 처리 속도는 측정으로 확인한다.

다른 후보: 네이티브 SQL `UPDATE ... RETURNING`으로 한 번에 바꾸기. 왕복은 더 적지만 `Order.expire()` 규칙과 이벤트 발행을
SQL로 다시 써야 해서 고르지 않았다.

### D2. 묶음이 실패하면 같은 범위를 한 건씩 다시 처리한다(1안)

- 묶음 트랜잭션이 실패하면 전체를 되돌린다. 같은 커서에서 `expireNext`를 최대 100번 불러 한 건씩 처리한 뒤 묶음으로
  돌아간다.
- `expireNext`의 try 안에서 `orderRepository.flush()`를 부른다. 커밋 때 나던 예외가 flush에서 나므로
  `OrderExpirationFailedException(orderId)`로 바뀌고, 청소는 그 id 뒤로 넘어간다. `OrderRepository`는 `Repository`를
  상속하므로 `void flush();`를 선언한다.
- 결과: 실패 주문 하나가 묶음 100건과 그 뒤 주문 전체를 막지 않는다(A1 해결).

다른 후보: 실패한 묶음을 반으로 나눠 다시 시도하기. 실패는 드물고 한 건씩 100번이면 충분해서 고르지 않았다.

### D3. 인덱스와 id 순서는 그대로 둔다

V6 `idx_orders_pending_id ON orders (id) WHERE status='PENDING'`과 id 순서를 쓴다. 묶음으로 바꿔도 "더 없나?" 조회는
순회마다 한 번이고, 그 비용은 작을 것으로 본다(B4, 미측정). 측정에서 보이면 `(expires_at, id)` 인덱스를 다시 본다.

### D4. 후처리는 그대로 두고 측정 뒤 정한다(1안)

후처리 한 건은 DB 문장 6개, 커밋까지 약 9번 오간다(Modulith 2.1.1 바이트코드로 확인, 트랜잭션 경계는 추정).

1. `CompletionRegisteringMethodInterceptor`가 리스너 앞에서 `markProcessing` → `UPDATE event_publication`
2. `OrderHoldSnapshotReader.read`가 `SELECT orders`, `SELECT order_seats`
3. Redis Lua 해제(DB 아님)
4. 리스너가 성공하면 `markCompleted` → 보관 모드에서 `SELECT`, `DELETE event_publication`, `INSERT event_publication_archive`

지금은 청소가 한 건씩 커밋해 후처리 작업도 하나씩 생기므로, 비동기 스레드 8개 중 1~2개만 바쁘다(추정). D1 뒤에는
커밋 한 번에 100건이 생겨 스레드 8개가 모두 바쁘고 DB 연결 10개 중 8개를 쓸 수 있다. 15,000건이 한꺼번에 만료되면
약 13만 5천 번 오감, 스레드 8개로 약 17초 걸린다(전부 추정). 그동안 사용자 요청은 남은 연결을 기다리고 RELEASED가 늦는다.

측정에서 아래를 보고 문제면 다음 후보를 고른다.

- Hikari 대기(지금 측정 도구가 보는 값)
- 후처리 지연 p95:
  ```sql
  select percentile_cont(0.95) within group (order by extract(epoch from completion_date - publication_date))
  from event_publication_archive where publication_date > now() - interval '15 minutes';
  ```
- 끝나지 않은 후처리: `select count(*) from event_publication where completion_date is null;`

| 후보 | 하는 일 | 비용 |
| --- | --- | --- |
| 묶음당 이벤트 1개 | 청소 묶음 100건을 이벤트 하나로 보내고 리스너가 한 번에 읽고 회차별로 Redis를 한 번씩 부른다. 100건에 약 900번 → 약 10번 | 반나절, `refactor/order-terminated-fields`와 충돌, 실패 시 100건 통째 재시도(해제는 멱등이라 안전) |
| `completion-mode: delete` | 완료 기록 3문장이 `DELETE` 1문장이 된다. 한 건 6문장 → 4문장 | 설정 한 줄, 위 지연 p95 쿼리를 못 쓴다 |

`markCompleted`가 메모리 `inProgress`에서 publication을 못 찾으면 `serialized_event`·`listener_id`로 찾는다. 이 컬럼에는
인덱스가 없어 `event_publication`을 훑는다(바이트코드로 확인, 언제 이 경로로 가는지는 추정: 재시작 뒤 재처리).

## 4. 근거

- 청소 속도 초당 약 130건: [11/17 운영 측정 일지](https://github.com/ticket-project/gatling-test/blob/master/docs/capacity-log/2026-11-17-prod-ecs-03-3-scale-out.md) P-036. 인덱스를 다시 만든
  16:47쯤 밀린 22,299건이 16:49:39에 0이 됐다. 그동안 새 만료분도 처리했으므로 실제 속도는 이보다 높다. 시작 시각이
  어림이라 대략치다.
- 같은 실험에서 인덱스가 없을 때 만료 조회 한 번이 348.7초 걸렸고, 밀림이 10분 만에 27,573건이 됐다. V6(`cbba671e`)가
  이것을 고쳤다.
- 만료 조회가 DB 부하의 약 53%였다(같은 일지 P-032, 인덱스 전).

## 5. 구현

아래를 구현했다. 설계와 다른 점: 묶음이 100건보다 적게 잡히면 더 잡을 주문이 없으므로 순회 끝 빈 조회를 하지 않는다(B4가 대부분의
순회에서 사라진다). 조회 개수는 `Limit` 인자로 넘기고 상수는 `ExpireOrderUseCase.BATCH_SIZE`다.

1. `OrderRepository`: 100건 조회 메서드, `void flush();`
2. `Order.orderSeats`에 `@BatchSize(size = 100)`, `application.yml`에 `hibernate.jdbc.batch_size: 100`
3. `ExpireOrderUseCase`: 묶음 메서드(트랜잭션 하나), `expireNext`의 try 안 `flush()`
4. `ExpirePendingOrdersUseCase`: 묶음 반복, 실패 시 한 건씩 최대 100번 뒤 묶음으로 복귀, 지연 지표는 주문마다 기록
5. `application.yml`의 "간격은 정확성과 무관" 주석 고치기
6. 테스트: 묶음 정상 처리, 묶음 중 한 건이 flush에서 실패할 때 나머지 처리·실패 건 건너뜀, 다른 서버가 잡은 행은
   건너뜀(`SKIP LOCKED`). 기존 `ExpireOrderUseCaseTest`·`ExpirePendingOrdersUseCaseTest`를 고친다.
