# ADR 0025: 주문 생성 뒤 Redis 선점 표시는 이벤트 보관함(outbox)을 거쳐 비동기로 쓴다

## 상태

일부 대체 → 0026

2026-11-25에 정했다. [ADR 0024](0024-order-holds-seats-in-db-redis-marks-after-commit.md) 결정 2의 "커밋 뒤 Redis 선점 표시"를 요청
스레드가 동기로 쓰던 방식에서 이벤트 보관함 listener가 비동기로 쓰는 방식으로 대체한다. 판정은 그대로 DB 선점 한 곳이다.
[ADR 0003](0003-spring-modulith-application-module-boundaries.md)의 `completion-mode: archive`도 `update`로 바꾼다.

## 배경

- ADR 0024에서 주문은 DB 트랜잭션이 커밋된 뒤 요청 스레드가 Redis 선점 표시(선점 키·점유 인덱스, 본인 선택 정리, HELD 발행)를 쓰고,
  실패하면 로그만 남겼다. 표시가 빠진 좌석은 선택 TTL(5분)이 지나면 DB 선점 기한까지 비어 보여, 다른 사용자가 골랐다가 주문에서
  `E6000`을 받는다. 판매는 정확하지만 다시 쓰는 장치가 없었다.
- 2026-11-06까지는 같은 표시를 이벤트 보관함으로 했다. 그때는 `completion-mode: archive`라 주문마다 DB 문장이 다섯
  (INSERT, 처리 중 UPDATE, SELECT, DELETE, archive INSERT)이었고, 그 비용 때문에 보관함을 뺐다.
- 이벤트 후처리 `@Async`가 상한 없는 `SimpleAsyncTaskExecutor`에서 돌았다(좌석 알림 executor 빈이 있어 Boot 기본 executor가 만들어지지 않았다,
  [주문 만료 묶음](../plans/order-expiration-batch.md) 6장).

## 검토한 안

| 안 | 내용 | 판단 |
| --- | --- | --- |
| A | 지금대로 두고 실패 알림만 | 사람이 받아도 할 일이 없고, 빈 좌석처럼 보이는 상태는 그대로다 |
| B | 화면(점유 조회)이 DB의 결제 전 선점도 읽음 | 표시가 빠져도 1초 안에 맞지만 조회·인덱스를 새로 두고 DB 부담을 재야 한다 |
| C | 보관함 + 동기 listener(커밋 뒤 같은 스레드) | 응답 전에 표시되지만 보관함 기록 두 문장이 응답 시간에 들어가고, outbox를 동기로 쓰는 예가 드물다 |
| **D** | **보관함 + 비동기 listener(`@ApplicationModuleListener`)** | **채택** |

완료 방식은 `archive`(5문장), `delete`(3문장, 완료 기록이 사라짐), `update`(3문장, 완료 기록이 남음)를 비교했다. 처리 이력과
지연을 남기려고 `update`를 골랐다. 늦게 도착한 이벤트는 주문을 다시 읽어 상태를 보는 방식(event notification)과 이벤트에 담긴 값만
쓰는 방식(event-carried state transfer)을 비교했다. 표시는 판정에 쓰지 않고 기한에 스스로 사라지므로 주문마다 읽기 한 번을 더하지 않는 쪽을
골랐다.

근거로 본 자료: Spring Modulith 문서 "Working with Application Events"(publication은 원래 트랜잭션에 함께 기록되고, 실패하면 남아
재처리된다. `@ApplicationModuleListener`가 모듈을 잇는 기본 방식이다), microservices.io "Transactional outbox"(메시지는 업무 데이터와
같은 트랜잭션으로 저장하고 별도 relay가 보낸다. 두 번 전달될 수 있어 받는 쪽은 멱등이어야 한다), Martin Fowler "What do you mean by
Event-Driven?"(event notification과 event-carried state transfer), Redis 문서 `SET`(`PXAT`), Spring Boot 문서 "Task Execution and
Scheduling"(사용자 `Executor` 빈이 있으면 기본 executor를 만들지 않는다).

## 결정

1. **주문 저장 트랜잭션에서 `OrderCreated`를 발행한다.** 회차, 좌석 번호순 좌석, 좌석별 판매 좌석 id, DB 선점 기한을 담는다. 클래스 이름,
   필드, listener id는 2026-11-06 전 것과 같게 두고 기한 필드만 더한다(schema 3).
2. **비동기 listener가 Redis 선점 표시를 쓴다.** 주문을 다시 읽지 않는다. 실패하면 던져 publication을 FAILED로 남기고, 1분마다 도는
   재처리가 다시 쓴다. 같은 값을 다시 써도 결과가 같다.
3. **표시는 DB 선점 기한과 같은 절대 시각에 풀린다.** 선점 키는 `PXAT`, 점유 인덱스 점수는 기한 epoch ms다. 기한이 Redis 시계로 이미
   지났으면 아무것도 쓰지 않는다. 늦게 처리돼도 기한을 넘겨 남지 않는다.
4. **완료 방식은 `update`다.** 끝난 publication은 `event_publication`에 COMPLETED와 완료 시각으로 남고 30일 뒤 지운다. 1분마다 도는 멈춤
   판정과 실패 재처리가 `status`로 찾으므로 `event_publication(status)` 인덱스를 둔다.
5. **`@Async`는 이름이 `taskExecutor`인 `ThreadPoolTaskExecutor`에서 돈다.** Boot builder로 만들어 `spring.task.execution.*`(스레드
   수·대기열·종료 대기)이 적용된다. 주문 취소·만료 후처리도 같은 executor를 쓴다.

## 결과

- 주문 응답은 표시를 기다리지 않는다. 응답 뒤 표시가 끝날 때까지(평소 수 ms, 후처리가 밀리면 그만큼) 다른 사용자 화면에서 그 좌석이 비어
  보일 수 있다. 그때 고른 사람은 주문에서 `E6000`을 받는다. 중복 판매는 없다.
- 표시가 실패하면 1분 안에 다시 쓴다. 서버가 처리 중에 멈추면 멈춤 판정(처리 중 10분) 뒤 다시 쓴다.
- 표시가 실패하고 재처리 전에 주문이 취소되면, 늦은 재처리가 표시를 다시 써서 그 좌석이 선점 기한까지 점유로 보인다. 표시 실패와 그 사이
  취소가 겹쳐야 하고, 판매는 정확하다.
- 주문마다 DB 문장이 셋 늘어난다(publication INSERT, 처리 중·완료 UPDATE). 부하 영향은 운영 측정으로 확인한다.
- 후처리 스레드가 executor 상한(기본 8)을 넘지 않는다. 몰리면 대기열에서 기다리므로 표시가 늦어질 수 있다.
- 롤링 배포 중 옛 버전은 `OrderCreated` 클래스가 없어 새 버전이 남긴 publication을 재처리하지 못한다. 새 버전이 재처리한다.
- `event_publication_archive`에는 더 쌓이지 않는다. 남은 행은 30일 정리 대상이 아니므로 필요하면 따로 지운다.
