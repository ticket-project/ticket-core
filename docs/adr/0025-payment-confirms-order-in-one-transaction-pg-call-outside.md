# ADR 0025: 결제 확정은 payment가 booking 공개 계약을 같은 트랜잭션에서 부르고, PG 호출은 트랜잭션 밖에 둔다

## 상태

채택

2026-11-22에 정했다. [#219](https://github.com/ticket-project/ticket-core/issues/219)의 "책임과 공개 계약"과 "원자성·실행 경계" 중
정상 승인과 늦은 승인을 정한다. 결과를 모르는 결제의 조회·보정, 같은 요청에 같은 결과 돌려주기, 웹훅, 발권, 환불은
[#218](https://github.com/ticket-project/ticket-core/issues/218)에서 따로 정한다.

## 배경

- 결제 승인으로 주문과 좌석을 확정하는 경로가 필요하다.
- 돈은 PG에서 움직이고 주문·좌석은 우리 DB에 있다. 둘은 한 번에 커밋되지 않는다.
- 이 결정이 따르는 앞선 결정: 결제는 주문 만료 시각 안에 승인까지 끝나야 하고 넘으면 취소한다([남은 작업](../todo.md)의 "결제 마감",
  2026-10-28). 확정은 좌석 임대를 `RESERVED`로 바꾸는 문장 하나로 좌석이 아직 이 주문 것인지도 본다([ADR 0023](0023-seat-lease-is-guarded-by-db.md)).

## 검토한 안

| 안 | 내용 | 판단 |
| --- | --- | --- |
| **A** | payment가 booking 공개 계약을 같은 트랜잭션에서 동기로 부른다 | **채택**. 결제 성공·주문 확정·좌석 판매가 커밋 하나다 |
| B | payment가 `PaymentApproved` 이벤트를 내고 booking 리스너가 확정한다 | 결제 성공과 주문 확정이 다른 커밋이다. "결제 성공, 확정 실패" 보상 경로가 하나 더 생기고, 늦은 승인 판정이 리스너 재시도 시각에 끌려간다 |
| C | booking이 결제까지 갖는다 | PG 장애·재시도 정책을 booking 밖으로 뺀 [ADR 0005](0005-performance-grade-price-ownership-and-payment-ticketing-modules.md)와 어긋난다 |
| D | PG 승인 호출을 DB 트랜잭션 안에서 한다 | PG 응답을 기다리는 동안(최대 read timeout) DB connection을 쥔다. 예매 오픈처럼 결제가 몰리면 pool이 바닥난다 |

## 결정

1. **PG는 토스페이먼츠 결제창이다.** 브라우저가 결제창에서 인증하고(돈은 빠지지 않는다), 서버가 승인 API를 불러야 결제가 끝난다.
   승인 직전에 서버가 금액과 기한을 확인하려고 이 두 단계 방식을 쓴다. 키는 API 개별 연동 키(`test_ck`/`test_sk`)다.
2. **의존 방향은 payment → booking이다.** booking은 payment를 모른다. booking 공개 계약 `OrderPaymentApi`는 둘뿐이다.
   - 결제할 주문 조회: 주문 id·총액·지금 결제할 수 있는지
   - 결제 확정: 호출자 트랜잭션 안에서만 부른다(`MANDATORY`). 확정할 수 없으면 `OrderNotConfirmableException`을 던져 호출자
     트랜잭션을 롤백시킨다.
3. **PG 호출 앞뒤에 짧은 쓰기 트랜잭션을 하나씩 둔다.** T1이 결제 시도를 `PROCESSING`으로 저장하고, 트랜잭션 밖에서 토스 승인을
   부르고, T2가 주문·좌석·시도를 함께 확정한다. 단계별 동작은 [예매 수명주기](../core-booking-lifecycle.md#결제-확정)에 있다.
   PG를 부르기 전에 저장하는 이유: 승인 뒤 서버가 멈추거나 응답을 못 받아도 시도 기록이 남아야 PG 조회로 정리할 수 있다.
4. **유효성 판정 시각은 T2를 실행하는 서버 시각이다.** 좌석 문장의 조건 `held_by_hold_key = 이 주문 AND held_until > now`가 판정한다.
   영향 행 수가 주문 좌석 수보다 적으면 만료됐거나 남에게 넘어간 것이다.
5. **늦은 승인은 취소한다.** T2에서 확정하지 못하면 T2를 롤백하고, 토스 취소 API로 돈을 돌려준 뒤 Payment를 `CANCELED`로 남긴다.
   응답은 `E9005`다.
6. **결과를 모르면 실패로 단정하지 않는다.** timeout·5xx·토스의 "처리 중/이미 처리됨" 응답이면 Payment를 `PROCESSING`으로 남기고
   `E9006`으로 응답한다. 토스 4xx 중 나머지(카드 거절 등)는 확정된 실패라 `FAILED`로 바꾸고 `E9004`로 응답한다. 주문은 기한까지 다시
   결제할 수 있다.
7. **같은 주문에 `PROCESSING` 시도가 있으면 새 시도를 T1에서 막는다(`E9003`).** 결과를 모르는 앞 시도가 실제로 승인됐다면 새 시도는
   이중 결제가 된다. 대가로 그 주문은 앞 시도가 정리될 때까지 다시 결제할 수 없다. 같은 토스 결제 번호·시도 번호가 동시에 들어오는 경우는
   `uk_payments_provider_payment_key`·`uk_payments_order_attempt`가 막는다.
8. **토스 승인·취소 호출에 `Idempotency-Key`를 붙인다.** 값은 결제 시도 키(`payments.payment_key`)이고 승인과 취소가 같은 값을 쓴다.
   토스는 멱등키·API 키·URL·HTTP 메서드 조합으로 중복을 판단해 같은 조합의 재요청에 첫 응답을 돌려준다(15일 유효,
   [토스 인증 문서](https://docs.tosspayments.com/reference/using-api/authorization)). 문서는 모든 POST API가 멱등키를 받는다고 하고
   승인 API를 따로 명시하지는 않는다.

## 결과

- 모듈 의존: payment → booking(api), member(api, 인증 회원), shared. booking의 의존은 그대로다.
- Payment 스키마(payment V2): `method`는 승인 응답에서 알게 되므로 NULL을 허용한다. `provider_payment_key`는 토스 최대 길이
  200자로 늘린다.
- 확정 커밋 뒤 Redis는 바꾸지 않는다. 확정 좌석이 화면과 좌석 선택에서 어떻게 보이는지는 [예매 수명주기](../core-booking-lifecycle.md#결제-확정)에 있다.
- 결과를 모르는 `PROCESSING` 결제의 PG 조회·보정, 같은 요청에 같은 결과 돌려주기, 웹훅, 발권, 환불은 이 결정에 들지 않는다(#218).
