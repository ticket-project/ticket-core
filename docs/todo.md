# 남은 작업

GitHub Issue로 옮기지 않은 것만 둔다. 미해결 항목의 추적 원본은 [CONTRIBUTING](../CONTRIBUTING.md#이슈와-라벨)대로 GitHub
Issues이므로, 착수하거나 Issue로 옮긴 항목은 여기서 지운다. 작업 대화에서 나왔지만 하지 않은 일도 사용자가 승인하면 아래
해당 절에 같은 형식으로 더한다.

2026-11-20에 2026-10-17·11-09 코드 리뷰, 외부 감사(2026-11-18), 과잉 설계 감사, ECS 전환, 수용량 측정에서 남은 항목을
Issue [#332](https://github.com/ticket-project/ticket-core/issues/332)~[#366](https://github.com/ticket-project/ticket-core/issues/366)으로 옮기고, 이미 있던 Issue(#218·#219·#222·#223·#254·#270·#275·#278·#279)에는 코멘트로 붙였다.
각 Issue의 "근거"에 옮기기 전 이 문서의 항목 이름과 리뷰 번호(P0-1, 10-28 B3 등)가 있다.

## 하나씩 정하는 중(2026-11-20)

결함 의심이라 Issue로 옮기기 전에 고칠지부터 정하는 항목이다.

- **소셜 로그인 실패 처리.** `CustomOAuth2UserService.loadUser`의 예외가 `OAuth2AuthenticationException`으로 감싸지지 않아
  실패 핸들러를 건너뛴다. 같은 이메일 계정 자동 연결은 제공자가 검증한 이메일만 쓰므로(`OAuth2UserInfoMapper`) 문제가 아니다.

## 할 일

- **주문 생성 주석의 경합 시간.** `CreateOrderUseCase` 클래스 주석은 선택 확인과 DB 선점 사이를 "몇 ms"라 적는다. 그 사이에 Hikari
  연결을 기다리므로 풀이 막히면 `connectionTimeout`(설정하지 않아 기본 30초)까지 늘 수 있다. 중복 판매는 DB 선점이 막으므로 주석만 고친다.
- **좌석 배치도 압축 주석.** `ShowSeatMapController` 주석은 운영 nginx가 응답을 압축한다고 적는다. 운영은 CloudFront와 ALB 뒤에 nginx가
  없고, CloudFront는 이 경로의 자동 압축을 끈다([CDN 계획](plans/cdn-public-gets.md)). 미리 만든 gzip을 보내는 이유를 지금 구성에 맞게 고친다.
- **ADR 0025 운영 비용 측정.** 다음 운영 수용량 측정에서 `OrderCreated` 처리 지연(`event_publication`의 `completion_date - publication_date`),
  주문당 늘어난 DB 문장 셋(publication INSERT, 처리 중·완료 UPDATE)의 시간·CPU 몫, `executor_queued_tasks{name="taskExecutor"}`를
  함께 본다([ADR 0025](adr/0025-order-hold-mark-via-event-publication.md) 결과).

## 정해야 할 것

- **seed·KOPIS README 중복.** `seed/README.md`와 KOPIS 도구 README가 같은 절차를 적는다. 추천은 그대로 두기(읽는 사람이 다르다).
- **옛 `event_publication_archive` 행.** `completion-mode: update`([ADR 0025](adr/0025-order-hold-mark-via-event-publication.md)) 뒤로
  이 표에는 새 행이 쌓이지 않고, `EventPublicationMaintenance`의 30일 정리는 `event_publication`의 완료 행만 지운다. 남은 행을 지울지
  둘지 정한다. 추천은 행 수를 확인한 뒤 그대로 두기(더 늘지 않고, 지난 처리 기록이다).
- **포화 중 502 원인 로그.** 2026-11-23 운영 측정에서 포화 중 기술 실패가 CloudFront 502로만 보였고 ALB 오류 지표는 0이라, 어느 쪽이
  연결을 끊었는지 가리지 못했다(gatling-test 일지 P-059). CloudFront 표준 로그나 ALB 액세스 로그로 가릴 수 있지만 S3 저장 비용이 든다.
  켤지, 켠다면 측정하는 날만 켤지 정한다.

## 결정 기록

다시 제안하지 않도록 남긴 결정이다.

### 하지 않기로 한 단순화

과잉 설계 감사가 제안했다가 철회한 것이다. 15,000석 배치도 응답 클래스 합치기(응답
+35%), `JwtAccessTokenCodec`을 Nimbus verifier로(만료 경계·오차가 다름), `SeatStatusRelay`를 `@Scheduled`로(스케줄러
1스레드라 알림이 밀림), `SchedulingConfigTest` 삭제(worker 끄기를 보는 유일한 테스트), `*SlicingSchemaTest` 삭제(엔티티
validate를 다른 테스트가 안 봄), `verifySeedNotInBootJar` 삭제,
장르 매핑 `hash32` 교체(분포 근거가 주석에 있음), `PerformanceSeatStateRow.state` 캐시(선택 판정이 씀).

### 좌석 선택 만료·주문 만료

2026-10-26에 멈췄다가 2026-10-28에 결정을 모두 마치고 구현했다(브랜치 `feat/expiration-and-seat-lock`,
[ADR 0022](adr/0022-seat-status-relay-and-single-expiration-claim.md) 채택). 결정 근거와 고르지 않은 안은
[스케일 아웃 결정 목록](plans/scale-out-decisions.md) D2-1·D2-2에 있다. 아래 "계획"은 사용자가 준 구현 계획(저장소에
없음)이고, 번호는 그 계획의 절 번호다. 남은 일은 Issue로 옮겼다: 다중 인스턴스 검증·계획 4절 시나리오 테스트 [#361](https://github.com/ticket-project/ticket-core/issues/361),
수용량 판정의 과부하 신호 [#354](https://github.com/ticket-project/ticket-core/issues/354), 결제 마감 구현 #219, 좌석 장부 클러스터 대응 [#365](https://github.com/ticket-project/ticket-core/issues/365). 이 절을 ADR·계획 문서와
대조해 지울지는 [#364](https://github.com/ticket-project/ticket-core/issues/364)에서 정한다.

정한 것:

- **좌석 알림 relay(D2-1).** Redis pub/sub relay로 모든 인스턴스에 나눈다. 채널 하나, 받는 쪽은 상한 없는 단일 스레드다.
  FE가 좌석 상태를 화면 진입 때 한 번만 읽고 그 뒤로는 WebSocket으로만 바꾸기 때문이다(FE 수정 불가). 구현했다가
  되돌렸다(`96036b8e` → `0ef9b371`). 되돌린 relay 테스트가 메시지를 못 받은 원인은 task executor 스레드 1개에 구독
  executor를 따로 주지 않은 테스트 설정으로 추정한다.
- **만료 처리(D2-2, 2026-10-28).** Redis 만료 알림을 쓰지 않는다.
  - 주문 선점 만료: `HoldKeyExpirationHandler`를 지우고, 짧은 주기 DB 청소(지금 `ExpirePendingOrdersUseCase`의
    `@Scheduled`)로 처리한다. 같은
    주문은 한 인스턴스만 처리한다(아래 중복 방지). 정보가 DB에 있으므로 DB만 보고 정한다.
  - 좌석 선택 만료: 선택 Lua가 선택 키와 함께 Redis 장부(Sorted Set, 값 "회차:좌석", 점수 만료 시각)에 쓰고, Worker가
    시각이 지난 항목을 Lua 한 번으로 꺼내 한 인스턴스만 처리한다. 좌석이 비어 있으면 같은 Lua 안에서 relay로
    `DESELECTED`를 보낸다. 정보가 Redis에만 있어 장부와 선택 키가 어긋나지 않는다.
  - 둘 다 구현하고 `RedisExpirationListenerConfig`(keyspace 구독과 기동 시 `CONFIG SET`)를 지웠다.
  - 계획 2.1·2.2(좌석 선택 만료 스케줄러를 두지 않고 keyspace `expired`를 쓴다)와 다르다. 2026-10-26의 좌석 선택
    claim 결정은 이것으로 대체됐다.
- **주문 청소의 중복 방지(2026-10-28).** 모든 인스턴스가 청소하고, 주문 한 건마다 트랜잭션을 열어
  `FOR UPDATE SKIP LOCKED`로 다른 인스턴스가 잠그지 않은 만료 주문 하나를 잠가 처리한다. 계속 실패하는 주문은
  `id > 마지막으로 본 id`로 같은 실행에서 다시 잡지 않는다. 계획 3.3·3.4("한 대만", Redis 분산 락)와 글자 그대로는 다르다.
  2026-11-18부터는 트랜잭션 하나에서 최대 100건씩 잠가 처리하고, 묶음이 실패하면 같은 범위를 한 건씩 다시 한다
  ([만료 묶음 계획](plans/order-expiration-batch.md) D1·D2).
- **주문 유효성의 기준(2026-10-28).** 주문이 살아 있는지는 상태가 아니라 만료 시각으로 정한다. 결제 확정·취소·상태 조회는
  상태가 PENDING이어도 만료 시각이 지났으면 끝난 주문으로 다룬다(결제 확정 거절, 취소 거절, 조회는 `EXPIRED`). DB
  상태를 바꾸는 일은 청소만 한다(계획 3.1). 예외였던 아래 "만료된 주문이 새 주문을 막을 때"는 2026-11-09에 뺐다. 상태만 보면 만료와 청소
  사이에 다른 사용자가 같은 좌석을 주문한 뒤 원래 주문이 결제되어 이중 판매가 된다. 상태 조회 응답 변경은 API 계약
  변경이라 FE 사용처를 확인한다.
- **청소 주기와 실행당 상한(2026-10-28).** 기본 5초(설정값), 실행당 상한 없음, 스케줄러 스레드는 기본값 1개 그대로.
  한 건씩 처리해 메모리·연결이 서버당 하나라 계획 3.7의 상한이 막을 문제가 없다. 계획 3.7과 다르다. 2026-11-18 묶음 뒤에도
  상한은 없고, 메모리는 주문 최대 100건, 연결은 하나다. 스케줄러 스레드는
  [#342](https://github.com/ticket-project/ticket-core/issues/342)를 본다.
- **만료된 주문이 새 주문을 막을 때(2026-10-28).** 같은 회원·회차의 새 주문이 기존 PENDING 때문에 E5004로 막힐 때
  (주문 전 확인 또는 유일 인덱스 위반), 그 주문의 만료 시각이 지났으면 그 자리에서 `EXPIRED`로 바꾸고 다시 진행한다.
  평소 주문 경로에는 비용이 없다. 계획 3.1("DB 상태 변경은 백그라운드만")의 예외다. 2026-11-09 `6c0bcec9`가 주문 생성
  전 진행 중 주문 조회와 함께 이 즉시 정리를 뺐다. 지금은 청소 전 만료 PENDING이 몇 초 동안 `E5004`를 내고, 청소가
  멈추면 계속 낸다. 커밋에 실패하는 주문 하나에 청소가 멈추던 문제는 [만료 묶음 계획](plans/order-expiration-batch.md)
  D2(2026-11-18)가 풀었다.
- **좌석 선택 장부·Worker(2026-10-28).** 전역 Sorted Set `seat:select:expiry`(값 "회차:좌석", 점수 Redis `TIME` 기준 선택
  만료 시각). 모든 인스턴스가 1초마다 Lua로 최대 100개 꺼내며 지우고(꽉 차면 바로 다시), 비어 있는 좌석만 relay로
  `DESELECTED`. 꺼낸 뒤 죽으면 그 알림은 버린다. 좌석 해제·주문 생성 때 장부 항목은 지우지 않는다.
- **좌석 락과 relay 발행 위치(2026-10-28).** 좌석 락을 걷어내고, 상태 변경·만료 장부 등록·relay `PUBLISH`를 스크립트
  하나에서 한다([ADR 0022](adr/0022-seat-status-relay-and-single-expiration-claim.md)). 구현했고 락 패키지는 `004b66b1`에서 지웠다. gatling-test의 `E6003`
  판정 규칙을 함께 고친다. 선점 인덱스도 `RSetCache`에서 선택 인덱스와 같은 일반 Sorted Set(Redis `TIME` 기준)으로 바꾼다.
- **관측 지표(2026-10-28, 계획 6절).** 청소 지연, 좌석 장부 적체, relay 전달 큐(`executor_queued_tasks`), 늦은 승인 자동
  취소 건수를 본다. 임계값은 구현·부하 측정 뒤에 정한다. 좌석 전체 재동기화 주기는 D2-5에서 보류, Redis 클러스터 대응은
  D1-5에서 정한다.
- **청소 조회 인덱스(2026-10-28).** 그때는 만들지 않기로 했고, 2026-11-17 booking V6 `idx_orders_pending_id`가 대체했다.
- **결제 마감(2026-10-28, 결제가 붙는다고 가정).** 결제는 승인까지 주문 만료 시각 안에 끝나야 하고, 넘으면 취소한다.
  승인 요청 직전에 만료 시각을 확인해 지났으면 요청하지 않고, 승인 응답이 만료 뒤에 오면 확정하지 않고 PG에 결제 취소를
  요청하며, 결과를 모르는 결제는 PG 결제 조회로 확인해 취소한다. 확정 때는 좌석 선점을 `RESERVED`로 바꾸는 문장 하나로 좌석이 아직 이 주문
  것인지도 본다([ADR 0023](adr/0023-seat-lease-is-guarded-by-db.md)). 결제 페이지에 들어갈 때 시간을 늘리지 않는다.

## 다른 저장소

### ticket-queue: 운영 Agent에 docker·프로세스 수집이 켜져 있다

- 사실: `ticket-queue/deploy/docker-compose.yml`의 `datadog-agent`는 `DD_PROCESS_AGENT_ENABLED: "true"`이고, docker 체크를
  끄는 빈 `docker.d` 마운트와 `DD_HOSTNAME`이 없다. 이 compose는 배포 때마다 서버 파일을 덮어써서 서버에서 고쳐도 사라진다.
- 영향: Core에서 15초마다 dockerd·containerd가 약 1코어를 쓰게 한 docker 수집(2026-11-10)이 queue에도 그대로 있어, 대기열을
  켜는 측정(Core 수용량 9단계)에서 같은 15초 멈춤이 숫자를 흔들 수 있다. Live Processes는 학생 팩 Pro에서 볼 수 없는데 CPU만 쓴다.
  호스트 이름이 EC2 ID라 Datadog 알림의 `host:ticket-queue-prod` 범위에 값이 안 들어온다.
- 후보: [Datadog 순서서](../ops/datadog/next-start-runbook.md) 4단계의 "제안" 블록(`DD_HOSTNAME`, `DD_PROCESS_AGENT_ENABLED: "false"`,
  빈 `docker.d` 마운트)을 queue 저장소 compose에 넣어 배포한다. queue EC2는 루트 볼륨이 없어 9단계 전에 스냅샷 복원부터 해야 한다.

### gatling-test: capacity README의 03 시나리오 요청 수

- gatling-test의 capacity 스크립트 README(`../gatling-test/scripts/capacity/README.md`)는 03 시나리오를 다섯 요청으로, 조회 응답에 공연 요약·주문 조회를 넣어
  적고 있다. Core 쪽 [Core 수용량](core-capacity.md#왜-userssec인가)은 세 요청이다.
