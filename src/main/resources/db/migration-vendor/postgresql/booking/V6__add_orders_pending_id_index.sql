-- 주문 만료 청소(OrderRepository.findNextExpirableForUpdateSkipLocked)가 만료된 PENDING 주문을 id 순서로 하나씩 찾는다.
-- 맞는 인덱스가 없어 회원·회차용 PENDING 인덱스나 기본키를 매번 처음부터 훑었다. 2026-11-17 운영 측정에서 RDS 부하의
-- 53%가 이 조회였다(gatling-test capacity-log 2026-11-17 P-032). 이 인덱스로는 커서(id) 다음부터 읽다가 처음 만난 만료
-- 주문에서 멈춘다. 주문 id는 생성 순서라 앞쪽 주문이 대개 먼저 만료된다.
-- 데이터가 있는 표라 쓰기를 막지 않게 CONCURRENTLY로 만들고, 트랜잭션 밖에서 돌도록 이 문장만 둔다(db/README.md).
CREATE INDEX CONCURRENTLY idx_orders_pending_id
    ON orders (id)
    WHERE status = 'PENDING';
