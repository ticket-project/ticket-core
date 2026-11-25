-- completion-mode: update(ADR 0025)에서는 끝난 publication이 event_publication에 30일 동안 남는다. 1분마다 도는
-- Spring Modulith의 오래 멈춘 publication 판정(PUBLISHED·PROCESSING·RESUBMITTED 상태 조회)과 실패 재처리
-- (FAILED 또는 상태 없음 조회)는 모두 status로 찾으므로, 인덱스가 없으면 쌓인 완료 행까지 매번 전부 훑는다.
-- 하루 한 번 도는 30일 지난 완료 행 삭제(completion_date 조건)는 훑어도 되어 인덱스를 두지 않는다.
-- 데이터가 있는 표라 쓰기를 막지 않게 CONCURRENTLY로 만들고, 트랜잭션 밖에서 돌도록 이 문장만 둔다(db/README.md).
CREATE INDEX CONCURRENTLY idx_event_publication_status
    ON event_publication (status);
