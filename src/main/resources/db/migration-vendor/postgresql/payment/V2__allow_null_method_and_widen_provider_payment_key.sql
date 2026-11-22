-- 결제 확정(ADR 0025)은 토스 승인 전에 결제 시도를 저장한다.

-- method: 결제 수단은 토스 승인 응답에서 알게 된다. 이 열을 읽는 코드는 Payment entity뿐이고 NULL을 @Nullable로 다룬다.
-- squawk-ignore ban-drop-not-null
ALTER TABLE payments ALTER COLUMN method DROP NOT NULL;

-- provider_payment_key: 토스 paymentKey는 최대 200자다(https://docs.tosspayments.com/reference).
-- VARCHAR 길이 확장은 이진 호환 타입 변경이라 표와 인덱스를 다시 쓰지 않는다
-- (https://www.postgresql.org/docs/current/sql-altertable.html, Notes).
-- squawk-ignore changing-column-type
ALTER TABLE payments ALTER COLUMN provider_payment_key TYPE VARCHAR(200);
