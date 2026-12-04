# 주문 생성 단순화 설계(2026-11-20)

상태: 정함·구현함(2026-11-20, [ADR 0024](../adr/0024-order-holds-seats-in-db-redis-marks-after-commit.md)). 남은 결정 1~4는 모두 추천대로 정했다.

## 쉬운 말 요약

- **선택은 지금처럼 클릭할 때 서버가 막는다.** 남이 고르는 중인 좌석은 고를 수 없고, 먼저 고른 사람이 좌석을 지킨다.
- **주문은 "본인 선택 확인 → DB 한 곳에서 판정·저장 → 커밋 뒤 Redis 표시" 세 단계로 줄인다.** 지금은 Redis 선점 키와 DB 선점이
  둘 다 좌석을 판정해서, 둘이 어긋날 때 되돌리는 코드(보상)와 어디서 막혔는지 가리는 조회가 붙어 있다. 판정을 DB 한 곳으로
  모으면 이것들이 사라진다.
- FE 계약(응답 모양, 주문 화면 동작)과 판매 정확성(DB 선점, ADR 0023)은 그대로다. Redis 호출 수도 주문당 2번으로 같다.

## 용어

- **선점**: 결제를 기다리는 동안 좌석을 한 주문에 묶어 두는 것. 원본과 판정은 DB(`performance_seats.held_by_hold_key`·`held_until`)다.
  2026-11-20 전에는 코드와 문서에서 "좌석 임대(lease)"라고 불렀다(코드 이름 `holdAvailableSeats`·`releaseHold`·`HeldSeat`로 바꿈).
- **선점 표시**: 커밋 뒤 Redis에 쓰는 선점 키와 점유 인덱스. 남이 그 좌석을 선택하지 못하게 하고 화면에 보여 준다. 판정하지 않는다.

## 정한 것

| 번호 | 정한 것 | 날짜 |
| --- | --- | --- |
| S1 | 선택 잠금을 유지한다. 클릭 때 서버가 막으면 충돌을 클릭 순간에 알려 주고 먼저 고른 사람을 지킨다. 웹소켓(화면에 얼마나 빨리 보여 주나)과는 따로 정하는 문제이고, 웹소켓을 줄여도 선택 잠금은 남긴다(비용이 작다) | 11-20 |
| S2 | 주문은 본인 선택을 확인한 뒤 DB 트랜잭션 하나에서 좌석을 판정하고 저장한다. Redis 선점은 주문 앞 판정에 쓰지 않고, 커밋 뒤 화면 표시(HELD)와 선택 잠금용으로만 쓴다 | 11-20 |

## 왜: 지금 구조의 문제

지금 주문 하나는 이렇게 돈다.

1. 입장 확인(판매 정책 1초 캐시, 1인 좌석 수).
2. Redis 선점 스크립트: 본인 선택 확인과 선점 키·메타 키·인덱스 쓰기. 결과 4종(저장, 남이 선점, 내가 선점, 선택 아님).
3. 2가 실패하면 원인 조회: DB 회원·좌석(별도 읽기 트랜잭션), 진행 중 주문, 선택 만료 기록.
4. DB 트랜잭션: 회원 확인 → 좌석 선점 → 표시값 → 주문 저장.
5. 4가 실패하면 Redis 선점을 되돌리고(보상) 다시 원인 조회. 예외 잡는 곳 4개.
6. 커밋 뒤 Redis 확정 스크립트: 선택 정리, HELD 발행.

좌석을 판정하는 곳이 둘이다. Redis 선점이 원래 판정자였고, 2026-11-16에 Redis 유실 대비로 DB 선점이 최종 판정자로 더해졌다
(ADR 0023). 그 뒤로 판정이 두 번이라 보상·원인 조회·오류 순서 분기가 생겼다. 그런데 선택 잠금 때문에 주문 시점에 그 좌석을
노리는 사람은 고른 본인 하나뿐이어서, 주문 앞 Redis 선점이 따로 막아 주는 것이 거의 없다.

## 실무 근거

조사(2026-11-20)에서 본 공통점은 "중복 판매는 마지막 단계의 원자적 확보(DB 조건부 갱신·고유 제약, Redis `SET NX` 등) 한 곳이 막는다"이다.
클릭 때 서버가 잡는 곳도 다음 단계에서 그 점유가 본인 것인지 다시 확인한다.

| 어디 | 클릭(선택) | 확정·주문 | 출처 |
| --- | --- | --- | --- |
| NOL 인터파크 | 클릭마다 서버가 잡음(`PreselectSeat`), 화면은 4초 폴링 | "선택 완료"에서 다시 확인, `PreOrder` 뒤 결제 10분 | [인터파크 관찰](../research/interpark-booking-2026-11-09.md) |
| Seats.io | 기본값은 안 잡음, 설정하면 클릭 때 15분 잡음 | 예매 때 그 점유 토큰인지 확인, 아니면 400 | docs.seats.io(세션 설정·임시 점유·예매 API) |
| Hello Interview "Design Ticketmaster" | Redis `SET NX EX` 10분 | 최종 보장은 DB | hellointerview.com |
| Newcastle United | 안 잡음 | "Seats aren't secured until payment is completed." | 공식 지원 |

- 원본 저장소를 먼저 쓰고 캐시를 뒤에 맞추는 순서: Azure Cache-Aside 패턴("writes the change to the data store and then invalidates...").
- 보상의 어려움: Azure Compensating Transaction 패턴("It's not easy to generalize compensation logic.").

## 새 흐름

```text
POST /api/v1/orders
1. 입장 확인              판매 정책(캐시)·예매 기간·(켜면) 입장권·1인 좌석 수       E3001·E3002·E8000~·E6001
2. 본인 선택 확인          Redis 읽기 1번(회원별 선택 인덱스)                        E4006·E4007·E5004
3. DB 트랜잭션 하나        회원 확인 → 좌석 선점(RETURNING) → 표시값 → 주문 저장      E404·E5004·E6000
4. 커밋 뒤 Redis 표시      스크립트 1번: 선점 키·인덱스 쓰기, 내 선택 정리, HELD 발행  실패해도 주문은 성공(로그)
```

### 1. 입장 확인

지금 `BookingPreflightReader.check`가 하는 두 줄(`BookingEntryGuard.check`, `ensureWithinHoldLimit`)을 use case가 직접 부른다.
`BookingPreflightReader`는 없앤다(실패 원인 조회 `requireBookable`도 3단계 안으로 옮기거나 없앤다).

### 2. 본인 선택 확인

회원별 선택 인덱스를 한 번 읽어(`getSelectedSeatIdsByMember`) 요청 좌석이 모두 들어 있는지 본다.

- 빠진 좌석이 있으면: 같은 회원·회차의 PENDING 주문이 있으면 `E5004`(앞 주문이 이미 선택을 정리함), 빠진 좌석이 모두 최근 만료면
  `E4007`, 아니면 `E4006`. 지금 `notSelectedError`와 같은 규칙이다.
- **원자적이지 않다.** 읽은 뒤 DB를 쓰기 전 몇 ms 사이에 그 선택이 마침 만료되고 남이 다시 고르면, DB는 먼저 온 이 주문에 좌석을
  준다. 다시 고른 사람은 주문 때 `E6000`을 받는다. 중복 판매는 없고, ADR 0021의 "선택이 살아 있는 좌석만"이 그 몇 ms 동안만 느슨해진다.

### 3. DB 트랜잭션

`PendingOrderCreator.create(hold)` 하나다(D6 그대로).

1. 회원 확인(`MemberLookupApi.requireActive`) → 탈퇴 회원 `E404`.
2. 좌석 선점 `UPDATE ... RETURNING`(D6) → 모자라면 같은 트랜잭션에서 같은 회원·회차의 PENDING 주문이 있는지 보고 `E5004`, 없으면
   `E6000`. 트랜잭션은 롤백한다.
3. 표시값(회차 단위 10분 캐시) → 주문·주문 좌석 저장. 유일 인덱스(`uk_orders_pending_member_performance`) 위반은 `E5004`.
4. 교착(`PessimisticLockingFailureException`)은 `E6000`.

Redis를 아직 쓰지 않았으므로 실패해도 되돌릴 것이 없다.

### 4. 커밋 뒤 Redis 표시(`markHeld`)

[ADR 0025](../adr/0025-order-hold-mark-via-event-publication.md)가 이 단계를 요청 스레드에서 이벤트 보관함 listener(비동기)로 옮기고
유지 시간을 DB 선점 기한(`PXAT`)으로 바꿨다. [ADR 0026](../adr/0026-order-hold-mark-best-effort-after-commit.md)이 다시 요청 스레드로
되돌렸다(`PXAT`는 유지). 아래는 ADR 0024 당시 설계다.

지금의 확정 스크립트(`CONFIRM_HELD_SCRIPT`)를 바꾼다. 좌석 키 n개를 한 번에 처리한다.

```text
KEYS: 1 회차 선점 인덱스, 2 회차 선택 인덱스, 3 회원 선택 인덱스, 4..3+n 선점 키, 4+n..3+2n 선택 키
ARGV: 1 TTL(ms), 2 holdKey, 3 회원 ID, 4 채널, 5 n, 6..5+n seatId, 6+n..5+2n HELD 메시지
- 선점 인덱스의 지난 항목 정리(지금 저장 스크립트와 같음)
- 좌석마다: 선점 키 = holdKey (PX TTL), 선점 인덱스 ZADD(만료 시각), 선택 키가 이 회원이면 지우고 두 선택 인덱스에서 ZREM, HELD 발행
- 선점 인덱스 PEXPIREAT(가장 늦은 만료)
```

- TTL은 판매 정책의 선점 시간이다. 스크립트 실행 시각부터 세므로 DB 선점 기한(요청 시각 + 선점 시간)보다 조금 늦게 풀린다. ADR 0023의
  "Redis hold는 선점 기한보다 조금 늦게 풀린다"가 그대로 성립한다.
- 그 좌석의 선택 키가 다른 회원 것이면(2단계의 몇 ms 경합) 건드리지 않는다. 그 회원은 주문 때 `E6000`을 받는다.
- 실패하면(Redis 장애) 로그만 남긴다. 좌석은 선택 TTL(5분) 동안 "고르는 중"으로 보이다가 비어 보인다. 그 사이 남이 골라 주문하면
  DB 선점이 `E6000`으로 막는다. 지금 확정 스크립트 실패와 같은 수준이다.
- 메타 키(`hold:key:...`)는 쓰지 않는다. "같은 회원이 이미 선점"을 가르던 용도인데 3단계의 PENDING 확인이 대신한다.

## 오류 코드

| 상황 | 지금 | 새 흐름 |
| --- | --- | --- |
| 예매 기간 밖, 입장권, 좌석 수 초과 | E3001·E3002·E8000~·E6001 | 같음 |
| 본인 선택 아님 / 선택 시간 지남 | E4006 / E4007 | 같음 |
| 더블클릭(같은 좌석·다른 좌석) | E5004 | E5004(2단계 PENDING 확인, 3단계 PENDING 확인·유일 인덱스) |
| 남이 잡은 좌석 | E6000 | E6000 |
| 탈퇴 회원 | E404 | E404 |
| 이 회차에 없는 좌석 / 판매 불가 좌석 | E4000 / E3003(400) | **남은 결정 1** |
| 문제가 여러 개 겹친 요청 | 예전 순서(E404 → E4000 → E3003 → …) | 흐름 순서(입장 → 선택 → 회원 → 좌석) |

FE는 주문 오류를 코드와 상관없이 같은 문구로 보여 준다(`SeatPageClient.tsx`). 응답 모양(`orderKey`, `status`, `expiresAt`,
`remainingSeconds`)은 그대로다.

## 경합과 실패

| 경우 | 결과 |
| --- | --- |
| 같은 좌석 더블클릭, 앞 요청이 커밋·표시까지 끝남 | 2단계에서 선택이 없음 → PENDING 있음 → E5004 |
| 같은 좌석 더블클릭, 앞 요청이 커밋만 끝남 | 2단계 통과 → 3단계 선점 0행 → PENDING 있음 → E5004 |
| 같은 좌석 더블클릭, 동시 | 뒤 트랜잭션이 행 잠금을 기다렸다가 0행 → E5004 |
| 다른 좌석으로 동시 주문(같은 회원) | 유일 인덱스 → E5004 |
| 선택 만료 경계의 몇 ms 경합 | 먼저 DB에 닿은 주문이 좌석을 가짐. 다른 쪽은 E6000. 중복 판매 없음 |
| Redis 선점·선택 유실 | DB 선점이 막음(ADR 0023 그대로) |
| 4단계 실패 | 주문은 성공. 화면 표시만 늦거나 빠짐(위 4절) |

## 롤링 배포

키 이름과 값 구조(선점 키 값 = holdKey, 선택 키 값 = 회원 ID)는 그대로라 점검 배포가 필요 없다.

- 옛 버전 주문은 DB 전에 선점 키를 쓰고, 새 버전 주문은 커밋 뒤에 쓴다. 어느 쪽이든 남은 그 좌석을 선택할 수 없어(선택 잠금) 주문 단계에
  들어오지 못하고, DB 선점이 최종 판정한다.
- 새 버전은 메타 키를 쓰지 않는다. 배포 중 옛 버전이 새 버전 주문의 더블클릭을 받으면 E5004 대신 E6000을 줄 수 있다.
- 취소·만료 해제 스크립트는 그대로 둔다(선점 키 compare-and-delete). 해제 스크립트의 메타 키 삭제는 옛 선점이 모두 끝난 뒤(10분) 지운다.

## 없어지는 것과 바뀌는 파일

- 없어짐: `HoldStore.saveIfAbsent`·`SaveResult`·`releaseWithoutNotice`, 저장 스크립트(`SAVE_IF_ABSENT_SCRIPT`), 메타 키 쓰기,
  `BookingPreflightReader`(+ 테스트), `CreateOrderUseCase`의 보상(`releaseHold`)과 예외 분기 대부분.
- 바뀜: `CreateOrderUseCase`(234줄 → 약 90줄 예상), `PendingOrderCreator`(선점 부족 원인 확인), `HoldStore.confirmHeld` → `markHeld`,
  `RedissonHoldStore`(스크립트), `OrderController` Swagger 설명(남은 결정 1에 따라).
- 그대로: 선택·해제·선택 만료 알림, 점유 조회, 취소·만료와 그 후처리, DB 선점 쿼리(D6).

## 테스트

- 단위: `CreateOrderUseCaseTest`(선택 분기, DB 실패 매핑, 커밋 뒤 표시, 표시 실패해도 성공), `PendingOrderCreatorTest`(선점 부족 → E5004·E6000).
- Redis 통합: `RedissonHoldStoreIntegrationTest`(markHeld가 선점 키·인덱스를 쓰고 본인 선택만 지우고 HELD를 발행, 해제는 그대로).
- DB 통합: `SeatLeaseIntegrationTest`, `PendingOrderCreationTransactionTest`.
- E2E: `BookingHappyPathE2ETest`, `SeatContentionE2ETest`, `TwoInstanceE2ETest`, `OrderControllerContractTest`.

## 문서·ADR

- 새 ADR: "주문은 DB 한 곳에서 판정하고 Redis 선점은 커밋 뒤 표시로 쓴다". ADR 0021의 "확인과 선점을 스크립트 하나에서"와 ADR 0022 결정 1의
  "주문 선점(본인 선택 확인 포함)" 스크립트를 대체한다. 선택 잠금(ADR 0001·0021의 선택 부분)과 DB 선점(ADR 0023)은 유지.
- [예매 수명주기](../core-booking-lifecycle.md)의 주문 생성 절, `CreateOrderUseCase` 주석은 "왜"만 짧게.

## 남은 결정

1. **주문에서 E4000·E3003을 뺄지.** 선택 API가 좌석 존재·판매 가능을 이미 확인하고(E4000·E3003), 판매 중 좌석 상태는 바뀌지 않는다.
   빼면 원인 조회가 사라지는 대신, FE 밖에서 회차에 없는 좌석으로 주문하면 400 E4000 대신 409 E4006을 받는다. FE는 영향 없음.
   **추천: 뺀다.**
2. **겹친 오류의 순서**를 흐름 순서로 둘지. **추천: 흐름 순서.** 예전 순서를 지키려면 원인 조회가 다시 붙는다.
3. **11·12번(선점 실행 방식, 주문 저장 SQL)**은 이번 범위에 넣지 않고 D6 그대로 둔다. **추천: 그대로.**
4. **해제 스크립트의 메타 키 삭제**는 이번 배포 뒤 한 번 더 정리한다. **추천: 다음 정리 때.**
