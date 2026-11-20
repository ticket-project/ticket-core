# 부분 인덱스와 값을 보지 않는 실행 계획(generic plan)

주문 만료 조회에 부분 인덱스를 더한 뒤(V6, 2026-11-17), "인덱스가 있어도 PostgreSQL이 그 인덱스를 쓰지 않는 계획으로 바뀔 수 있다"는
위험을 정리한다. 운영에서 아직 일어나지 않았고, 왜 안 일어났는지도 확인하지 못했다. 마지막 절의 순서로 재현해 확인한다.

근거 측정은 gatling-test capacity-log 2026-11-17 일지(P-032)다.

## 대상

- 조회: `OrderRepository.findExpirableForUpdateSkipLocked` → Spring Data 파생 쿼리
  `findByStatusAndExpiresAtLessThanEqualAndIdGreaterThanOrderByIdAsc(…, Limit)`. 주문 만료 worker(`ExpirePendingOrdersUseCase`)가 5초마다,
  Core마다, 최대 100건 묶음마다 부른다(2026-11-18부터, 그 전에는 주문 한 건마다).
- 실제 SQL(운영 로그): `... where o1_0.status=$1 and o1_0.expires_at<=$2 and o1_0.id>$3 order by o1_0.id fetch first $4 rows only
  for no key update of o1_0 skip locked`. **상태도 `$1` 매개변수다.**
- 인덱스(V6): `CREATE INDEX CONCURRENTLY idx_orders_pending_id ON orders (id) WHERE status = 'PENDING'`.

## 쉬운 설명

- Core는 DB에 1분에 수천 번 같은 질문을 한다: "만료된 ○○ 상태 주문 최대 100건 줘. ○○은 지금 알려줄게."
- 처음엔 DB가 매번 ○○을 보고 길을 찾는다. ○○이 결제 대기면 결제 대기 전용 목록(부분 인덱스)을 본다. 빠르다.
- 같은 질문이 계속 오면 DB는 "길을 하나로 정해 두자"고 할 수 있다. 이때는 ○○을 안 보고 정하므로, ○○이 다른 상태일 수도 있는
  계획에 결제 대기 전용 목록을 넣을 수 없다. 기본키 훑기 같은 다른 길을 탄다. 느리다.
- DB는 이 결정을 **DB 연결이 새로 생길 때, 통계가 바뀔 때** 다시 한다. 그래서 "지금 잘 탄다"가 "계속 잘 탄다"를 보장하지 않는다.

## 자세한 흐름

관여하는 것: Hibernate(값 자리를 `?`로 둔 SQL을 만든다), PostgreSQL JDBC 드라이버(같은 SQL이 반복되면 DB에 준비된 조회로 등록한다,
`prepareThreshold` 기본 5), PostgreSQL 계획 저장(plan cache). 운영 설정은 모두 기본값이다(JDBC 주소 옵션 없음, Hikari는 이름만 지정).

DB 연결마다 따로 일어난다(Core 한 대당 연결 10개).

1. 1~4번째 실행: 드라이버가 SQL과 값을 함께 보내고, DB는 매번 값을 보고 계획한다(custom). 부분 인덱스를 쓴다.
2. 5번째 실행: 드라이버가 이름 붙은 준비된 조회(server-side prepared statement)로 등록한다.
3. 준비된 조회의 처음 5번: DB는 값을 보고 계획하며 예상 비용 평균을 기록한다.
4. 그다음부터: "값을 안 보는 계획(generic)의 예상 비용"과 "custom 평균 예상 비용 + 매번 계획 세우는 비용"을 비교해, generic이 싸면
   generic으로 바꾸고 그 연결에서 계속 쓴다. generic은 상태가 `'PENDING'`인지 모르므로 부분 인덱스를 쓸 수 없다.

### generic이 싸 보일 위험

값을 모르면 DB는 기본 추측을 쓴다. `status = $1`은 상태 4종류라 행의 1/4이 맞는다고 보고(실제 PENDING은 1% 미만),
`expires_at <= $2`·`id > $3`도 각각 1/3쯤 맞는다고 본다. 그러면 "맞는 행이 많으니 `ORDER BY id LIMIT 1`은 기본키 순서로 몇 행만 읽으면 된다"는
아주 작은 예상 비용이 나온다. 실제 PENDING은 최신 id(표 끝)에 몰려 있어 수백만 행을 읽는다.

### 결정을 다시 하는 순간

| 순간 | 운영에서 얼마나 자주 | 설명 |
| --- | --- | --- |
| DB 연결이 새로 생길 때 | 약 30분마다(Hikari 기본 `maxLifetime`), Core 재시작·배포, 연결 오류 뒤 | 새 연결은 1번부터 다시 |
| 통계 갱신 | 데이터가 많이 바뀌면 자동(autovacuum의 ANALYZE). 부하 테스트는 주문을 수만~수십만 건씩 바꾼다 | 저장된 계획이 무효가 되고 다시 저울질 |
| 표 구조 변경 | 인덱스 추가·삭제 | |

## 지금까지 본 것(2026-11-17)

| 어디서 | 조건 | 계획 | 시간 |
| --- | --- | --- | --- |
| 로컬(주문 573만, PENDING 4,493) | 인덱스 없음 | 기본키 훑기, 573만 행 거름 | 1.2~1.9초 |
| 로컬 | 인덱스 있음, custom | `idx_orders_pending_id` | 0.04ms |
| 로컬 | 인덱스 있음, **generic 강제**(`plan_cache_mode = force_generic_plan`) | 기본키 훑기 | 1.26초 |
| 로컬 | 인덱스 있음, 상태를 SQL 값으로 고정, generic 강제 | `idx_orders_pending_id` | 0.04ms |
| 로컬 | `(status, id)` 일반 인덱스(189MB), generic 강제 | 기본키 훑기 | 1.2초 |
| 운영(Core 1대 A-B-A 실험) | 인덱스 있음 | 로그의 계획은 모두 custom, 새 인덱스 사용. PI에서 만료 조회가 부하 상위에서 사라짐 | 느린 로그 1건 362ms |
| 운영 | 인덱스를 지운 직후(PENDING 약 3만 6천으로 추정), **custom**인데도 | 기본키 훑기(예상 비용 10.98) | **348.7초** |

- 로컬의 "인덱스를 안 탔다"는 generic을 **강제로** 만든 최악의 경우다. 운영은 스스로 custom을 골랐다.
- 운영의 348.7초는 generic이 아니라 custom이다. 인덱스가 없으면 값을 보고도 같은 낙관(앞쪽 몇 행이면 된다)에 빠진다.
  인덱스가 없을 때는 PENDING 수에 따라 계획이 바뀌었다(오전: 회원·회차 PENDING 인덱스 훑기, 오후: 기본키 훑기).

## 확인하지 못한 것

위 규칙대로라면 generic이 이길 수도 있어 보이는데 운영 로그에는 custom만 있었다. 후보는 둘이고 둘 다 추정이다.

1. 새 인덱스 덕분에 custom 예상 비용이 generic 예상보다도 작았다.
2. 이 조회가 드라이버에서 준비된 조회로 등록되는 조건(같은 Statement 재사용 등)이 맞지 않았다.

## 막는 방법

| 방법 | 장점 | 단점 |
| --- | --- | --- |
| a. 쿼리에서 상태를 `'PENDING'` 값으로 고정(`@Query`의 JPQL enum 리터럴) | 이 조회만 고친다. generic이어도 부분 인덱스를 쓴다 | 코드 한 줄 |
| b. DB 설정 `plan_cache_mode = force_custom_plan` | 코드 수정 없음 | 모든 조회의 계획 비용이 늘고 다른 조회에도 영향 |
| c. JDBC `prepareThreshold=0` | 코드 수정 없음 | 모든 조회가 준비된 조회를 안 쓴다 |

원인이 이 조회 하나라 a를 고른다(1b 단계). 측정 계획은 1a(인덱스만) → 측정 → 1b(a) → 측정이다.

## 재현 순서(할 일)

운영 DB는 SSM 포트 포워딩으로 접속한다(측정 계정 `loadtest_ro`는 행 잠금 권한이 없어 `FOR NO KEY UPDATE SKIP LOCKED`를 빼거나,
앱 계정으로 `BEGIN; ... ROLLBACK;` 안에서 한다).

1. **DB가 스스로 generic을 고르는지 본다(기본 설정).** 한 psql 세션에서:

   ```sql
   PREPARE q(varchar, timestamp, bigint, int) AS
     SELECT o.* FROM orders o WHERE o.status = $1 AND o.expires_at <= $2 AND o.id > $3 ORDER BY o.id LIMIT $4;
   -- 같은 값으로 7번 이상
   EXECUTE q('PENDING', localtimestamp, 0, 1);
   SELECT name, generic_plans, custom_plans FROM pg_prepared_statements;  -- PG 14+
   EXPLAIN EXECUTE q('PENDING', localtimestamp, 0, 1);                       -- $가 보이면 generic
   ```

   PENDING이 적을 때(측정 전)와 많을 때(측정 직후), `ANALYZE orders` 전후로 각각 해 본다.
2. **generic이 인덱스를 못 쓰는 것을 운영 증거로 남긴다.** `SET plan_cache_mode = force_generic_plan;` 뒤 `EXPLAIN (ANALYZE, BUFFERS) EXECUTE q(...)`.
3. **Core가 실제로 준비된 조회를 쓰는지 본다.** 측정 중 잠깐 `auto_explain.log_min_duration`을 낮춰(예: 0~10ms, 수 분만) 만료 조회 계획에
   `$1`이 찍히는지 본다. 끝나면 200으로 되돌린다.
4. **1b 배포 뒤 1·2를 다시 한다.** 상태를 값으로 고정한 SQL은 generic에서도 `idx_orders_pending_id`를 써야 한다.
