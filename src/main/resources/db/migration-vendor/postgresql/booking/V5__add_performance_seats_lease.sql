-- 좌석 임대: 이 판매 좌석을 어느 hold(주문)가 언제까지 잡았는가. 주문 생성이 "비었거나 기한이 지난" 좌석에만 적고, 못 적으면
-- 주문을 거절한다. Redis hold를 잃어도 같은 좌석이 두 활성 주문에 들어가지 않게 DB가 최종 판정한다(ADR 0023).
-- nullable 열 추가뿐이라 직전 버전이 그대로 돈다. 좌석 PK로만 찾으므로 인덱스는 없다.
ALTER TABLE performance_seats ADD COLUMN held_by_hold_key VARCHAR(64);
ALTER TABLE performance_seats ADD COLUMN held_until TIMESTAMP(6);
