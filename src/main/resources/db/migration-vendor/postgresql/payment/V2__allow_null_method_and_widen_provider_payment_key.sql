-- 결제 확정(ADR 0025)에 맞춘다.
-- method: 결제 수단은 토스 승인 응답에서 알게 된다. 결제 시도를 승인 전에 저장하므로 NULL을 허용한다.
-- provider_payment_key: 토스 paymentKey는 최대 200자다. 승인 전에 저장해 같은 결제의 중복 확정 요청을 유일 제약으로 막는다.
-- 길이를 늘리는 VARCHAR 변경은 PostgreSQL이 표를 다시 쓰지 않는다. 표도 아직 비어 있다(결제 흐름이 없었다).
-- 롤링 배포 중 옛 버전은 결제 시도를 쓰지도 읽지도 않는다(결제 흐름이 없었다). NULL을 받는 쪽이 없다.
-- squawk-ignore ban-drop-not-null
ALTER TABLE payments ALTER COLUMN method DROP NOT NULL;

-- squawk-ignore changing-column-type
ALTER TABLE payments ALTER COLUMN provider_payment_key TYPE VARCHAR(200);
