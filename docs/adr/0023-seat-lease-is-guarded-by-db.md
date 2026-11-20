# ADR 0023: 좌석 하나는 활성 주문 하나에만 — DB가 최종 판정한다

## 상태

채택

2026-11-16에 정했다. 리뷰 P0-5(좌석 단위 DB 방어선)를 정한다. booking V5 migration으로 구현했다.

> 2026-11-20 갱신(D6): 주문 생성 임대는 판매 좌석 id가 아니라 회차·좌석 번호(`performance_id`, `seat_id`)로 찾고,
> `RETURNING`으로 판매 좌석 id·단가·등급을 돌려준다. 주문 생성이 좌석을 미리 읽던 SELECT를 이 문장이 대신한다.
> 조건(`state = 'AVAILABLE'`, 임대 없음 또는 기한 지남)과 행 잠금·재평가, 취소·확정은 아래 결정 그대로다.

> 2026-11-20 용어·구조([ADR 0024](0024-order-holds-seats-in-db-redis-marks-after-commit.md)): 이 ADR의 "좌석 임대"는 지금 "선점"이라
> 부른다(코드 `holdAvailableSeats`·`releaseHold`·`HeldSeat`). 주문 생성은 Redis를 쓰기 전에 DB에서 선점하고, Redis 선점 키는 커밋 뒤
> 화면 표시로만 쓴다. DB가 최종 판정한다는 이 결정은 그대로다.

## 배경

- 지금 "같은 좌석을 두 주문이 동시에 갖지 않는다"는 Redis hold(선점 키)만 지킨다. DB는 booking V4의
  `uk_orders_pending_member_performance`로 "회원·회차당 PENDING 하나"만 막고, 좌석 단위 제약은 없다
  (`order_seats`의 유일 제약은 `(order_id, performance_seat_id)`, 한 주문 안의 중복만 막는다).
- 2026-11-16 E-6에서 Core Redis를 AOF 없는 ElastiCache로 정해 D1-4(AOF)를 대체했다. Redis가 재시작·장애 조치로
  데이터를 잃으면 살아 있는 PENDING 주문의 좌석이 비어 보이고, 다른 회원이 같은 좌석으로 PENDING을 또 만든다.
  결제 확정을 붙이면 이중 판매다.
- `Order.confirm()`은 만료 시각을 보지 않는다. 호출하는 곳은 아직 없다(결제 미구현).
- 주문이 살아 있는지는 상태가 아니라 만료 시각(`expires_at`)으로 정한다. 상태를 `EXPIRED`로 바꾸는 청소는 5초
  간격이라, hold 키가 TTL로 풀린 뒤 몇 초 동안 DB에는 `status = 'PENDING'`인 만료 주문이 남는다.
- hold 만료 시각은 앱 시계로 `now + holdDuration`이고 Redis TTL은 Lua가 실행된 Redis 시각부터 센다. 그래서 Redis hold는
  DB `expires_at`보다 (요청 지연만큼) 조금 늦게 풀린다.

## 검토한 안

공통 요구: 같은 좌석에 살아 있는 주문(PENDING이고 만료 전, 또는 CONFIRMED)이 둘 생기면 DB가 거절한다. 거절은 기존
오류 코드 `E6000`(좌석이 이미 선점되었습니다)으로 낸다. FE가 이미 아는 코드라 응답 형식은 그대로다.

### A. `order_seats`에 부분 유일 인덱스

`order_seats`에 활성 여부 열(예: `active BOOLEAN`)을 더하고 `CREATE UNIQUE INDEX CONCURRENTLY ... (performance_seat_id)
WHERE active`.

- 막는 것: 활성 표시가 남은 두 주문.
- 해제: 취소·만료·청소 때마다 그 주문의 `order_seats`를 함께 UPDATE해야 한다. 부분 인덱스 조건에 `now()`를 쓸 수 없어
  만료 시각을 조건으로 못 쓴다 → 만료됐지만 청소 전인 PENDING(최대 약 5초)이 새 주문을 막는다. hold가 이미 풀려
  정상 진행해야 할 다른 회원이 `E6000`을 받는다. 피하려면 주문 생성이 남의 만료 주문을 그 자리에서 만료시켜야 하는데,
  2026-11-09에 걷어낸 "그 자리 만료"를 남의 주문에까지 다시 들이는 셈이다.
- 동시성: 늦게 커밋하는 쪽 INSERT가 유일 위반(`DataIntegrityViolationException`)으로 실패한다. 지금 이 예외를 `E5004`로
  바꾸는 곳이 있어 회원 유일 인덱스 위반과 제약 이름으로 갈라야 한다.
- 롤링 배포: 옛 버전은 `active`를 모르고 INSERT한다 → 기본값이 필요하다. 옛 버전이 만든 주문이 취소·만료돼도 `active`를
  끄지 않는다 → 배포 사이에 남은 행이 영구히 좌석을 막을 수 있다. 기존 행 채우기(backfill)와 `CONCURRENTLY` 인덱스는
  파일을 나눠야 하고, 이미 겹친 행이 있으면 인덱스 생성이 실패한다(운영 데이터는 조회하지 않았다. 결제가 없어
  CONFIRMED는 0건이고, PENDING이 겹쳤다면 Redis 손실이 있었다는 뜻이다).
- 성능: 주문 생성 INSERT에 인덱스 갱신 하나. 취소·만료마다 `order_seats` UPDATE가 하나 더.

### B. 좌석 임대 표를 따로 둔다(`seat_leases`)

`seat_leases(performance_seat_id PK, hold_key, held_until)`. 주문 생성 트랜잭션에서
`INSERT ... ON CONFLICT (performance_seat_id) DO UPDATE SET ... WHERE seat_leases.held_until <= :now`.

- 막는 것: 만료 전 임대가 있는 좌석. 만료 시각을 비교하므로 청소를 기다리지 않는다.
- 해제: 만료는 아무것도 안 한다(다음 주문이 덮어쓴다). 취소는 `held_until = :now`로 당긴다. 확정은 `held_until`을
  무한대로(또는 확정 표시) 바꾼다.
- 동시성: 같은 좌석 행에서 뒤 트랜잭션이 기다렸다가, 앞이 커밋하면 조건이 거짓이 되어 0행 → 영향 행 수가 좌석 수보다
  적으면 `E6000`으로 롤백.
- 롤링 배포: 새 표라 옛 버전에 영향이 없다. 옛 버전이 만든 주문은 임대가 없어 배포 중 몇 분은 DB 방어가 비고 Redis만
  지킨다(그 주문들은 hold 시간 안에 끝난다). 새 표는 비어 시작해 기존 데이터 겹침과 무관하다.
- 성능: 주문 생성 트랜잭션에 문장 하나(좌석 수만큼 행). 취소에 하나. 행 수는 판매 좌석 수를 넘지 않는다.
- 비용: 새 표·매핑이 생기고, 결제 확정 때 `performance_seats.state`와 임대 두 곳을 바꿔야 한다.

### C. `performance_seats` 행에 임대를 적는다 — 추천

판매 좌석 행은 좌석마다 이미 하나 있다(`uk_performance_seats_performance_seat`). 여기에 nullable 열 두 개
`held_by_hold_key VARCHAR(64)`, `held_until TIMESTAMP(6)`를 더하고, 주문 생성 트랜잭션에서

```sql
UPDATE performance_seats
   SET held_by_hold_key = :holdKey, held_until = :expiresAt
 WHERE id IN (:performanceSeatIds)
   AND state = 'AVAILABLE'
   AND (held_until IS NULL OR held_until <= :now)
```

영향 행 수가 좌석 수와 다르면 `E6000`으로 롤백한다.

- 막는 것: B와 같다. 만료 시각으로 판정해 청소 지연과 무관하고, Redis hold보다 조금 먼저 풀리므로 정상 흐름에서
  잘못 막는 일이 없다.
- 해제: 만료는 아무것도 안 한다. 취소는 같은 트랜잭션에서
  `SET held_until = :now WHERE id IN (...) AND held_by_hold_key = :holdKey`(주문 좌석의 PK로 찾는다, 새 인덱스 없음).
- 확정(결제를 붙일 때): `SET state = 'RESERVED' WHERE id IN (...) AND held_by_hold_key = :holdKey AND held_until > :now`.
  영향 행 수가 모자라면 만료됐거나 남에게 넘어간 것이다. 이미 있는 `state`(#219)와 `idx_performance_seats_reserved`를
  그대로 쓰고, 승인 직전 만료 확인도 이 문장 하나가 한다. `Order.confirm()`에도 만료 시각 확인을 넣는다.
- 동시성: B와 같다(행 잠금 → 앞이 커밋하면 PostgreSQL이 조건을 다시 평가해 0행). 좌석 집합이 엇갈린 두 주문이 동시에
  오면 교착(deadlock)이 날 수 있고 PostgreSQL이 1초 안에 한쪽을 끊는다 → 그쪽도 `E6000`. Redis hold가 먼저 막으므로
  이 경합은 Redis 손실 뒤에만 생긴다.
- 롤링 배포: nullable 열 추가뿐이라 옛 버전 그대로 돈다(`PerformanceSeat`은 상태를 바꾸는 메서드가 없어 옛 버전이 이
  행을 UPDATE하지 않는다). 인덱스·backfill 없음, squawk 문제 없음. 배포 중 옛 버전 주문의 공백은 B와 같다.
- 성능: 주문 생성 트랜잭션에 PK로 찾는 UPDATE 하나, 취소에 하나. 만료 청소·좌석 조회 쿼리는 그대로다. 좌석 지도 등이
  읽는 표의 행이 주문마다 새 버전이 되므로 표·인덱스 부풀음(dead tuple)이 B보다 조금 늘 수 있다(autovacuum 몫, 측정 전).
- 비용: 새 표·entity 없음. 판매 좌석 행이 "편성"과 "누가 언제까지 잡았나"를 함께 갖는다.

### D. 결제 확정 때만 막는다(스키마 변경 없음)

확정 트랜잭션에서 `performance_seats`를 잠그고 `AVAILABLE → RESERVED`로 바꾼다.

- 이중 판매는 막지만 겹친 PENDING은 그대로 생긴다. 사용자는 결제(PG 승인)까지 한 뒤에야 거절되고 승인 취소가 필요하다.
  이번 완료 조건("두 활성 주문을 DB가 거절")을 채우지 못한다. C를 고르면 확정 부분은 C 안에 들어 있다.

## 결정

C. 판매 좌석 행에 임대(`held_by_hold_key`, `held_until`)를 적고, 주문 생성·취소·확정이 그 행을 조건부로 바꾼다. Redis는
빠른 문지기, 좌석의 최종 판정은 DB다.

## 결과

- 주문 생성 DB 트랜잭션에 UPDATE 하나가 늘고, 좌석 충돌을 DB가 `E6000`으로 거절한다.
- 주문 만료는 DB에서 할 일이 없다. 청소 지연이 판매 정합성에 영향을 주지 않는다는 기존 원칙이 그대로 유지된다.
- 결제 확정은 이 임대를 `RESERVED`로 바꾸는 한 문장으로 승인 직전 확인을 한다(결제 구현 때).
- Redis 데이터 손실 뒤에도 겹친 활성 주문은 생기지 않는다. 대신 Redis가 비어 보이는 좌석을 고른 사용자는 주문에서
  `E6000`을 받는다(좌석 상태 화면은 Redis 기준이라 그 좌석이 비어 보인다 — DB 임대로 화면을 고치는 일은 하지 않는다).
