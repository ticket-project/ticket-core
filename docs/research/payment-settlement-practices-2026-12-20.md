# 결제·정산 업계 공개 사례(2026-12-20)

토스페이먼츠·카카오페이·네이버페이·쿠팡·배민·당근페이가 직접 공개한 결제·정산 설계를 주제별로 모았다.
[금융 기능 정의](../plans/finance-features.md)의 근거다.

- **자료원**: 회사 기술블로그, 회사 공식 개발자 문서, 회사 뉴스룸. 개인 요약 글, 채용 공고, 언론 기사는 쓰지 않았다.
- **확인 방법**: 2026-12-20에 페이지 본문을 직접 열어 확인했다. 컨퍼런스 영상은 보지 않았다. 회사가 쓴 내용이 아니라 해석이면
  "(추론)"으로 표시한다.
- **한계**: 쿠팡은 결제 엔지니어링 글이 사실상 없어 판매자 정산 API 문서와 MSA 전환 글로만 채웠다. 회사가 공개하지 않은 것은
  "안 한다"는 뜻이 아니다.

## 회사 유형과 구조

회사는 두 유형이고, "결제를 나눈다"의 뜻이 다르다.

| 유형 | 회사 | 주문의 위치 | 나누는 단위 |
| --- | --- | --- | --- |
| 결제가 사업인 회사 | 토스페이먼츠, 카카오페이, 네이버페이, 당근페이 | 고객사(가맹점)에 있다 | 결제창·승인·대외 기관 통신·정산 같은 기능 |
| 자기 서비스에 결제를 붙인 회사 | 배민, 쿠팡 | 회사 안에 주문과 결제가 함께 있다 | 주문 시스템과 결제 시스템 |

티켓은 두 번째 유형이다.

- **토스페이먼츠**: 회사 안의 MSA 서비스가 150개를 넘는다. 회사 전체의 수다. "MSA별 격리된 DB"는 같은 글의 현대화 목표 항목이다
  ([20년 레거시를 넘어](https://toss.tech/article/payments-legacy-1), 2025-10-16). 결제·정산·취소·회계가 원장 테이블 하나를 함께 써서
  다른 팀 배포가 결제 장애로 이어질 위험이 있었다. 그래서 결제팀 전용 MySQL 원장을 새로 만들고, 다른 도메인은 원장 DB를 직접 조회하지
  않고 Kafka 이벤트를 구독한다([레거시 결제 원장](https://toss.tech/article/payments-legacy-5), 2025-12-01).
- **카카오페이**: 결제 시스템이 수십 개 서버로 되어 있고 온라인·오프라인·해외 결제가 각자 DB를 쓴다
  ([MSA 환경의 네트워크 예외](https://tech.kakaopay.com/post/msa-transaction/), 2022-05-25). 서비스 전체 트랜잭션은 사가로,
  `@Transactional`은 한 서비스 안의 DB 원자성에만 쓴다([JPA Transactional](https://tech.kakaopay.com/post/jpa-transactional-bri/),
  2025-01-23). MSA로 바꿀 때 인증·승인 DB부터 나누라고 회고한다
  ([온라인 결제 2.5배 성능 개선기](https://tech.kakaopay.com/post/improve-service-performance/), 2023-12-07).
- **네이버페이**: 결제팀이 결제 이벤트를 Kafka로 내고 금융연동팀이 구독한다
  ([쿠버네티스에서 카프카 리밸런싱 방지하기](https://medium.com/naverfinancial/k8s에서-카프카-리밸런싱-방지하기-c9452a239c28), 2023-02-16).
  정산 DB는 가맹점 기준으로 샤딩하고 조회용 MongoDB를 따로 둔다
  ([MongoDB CQRS 성능 개선기](https://medium.com/naverfinancial/test-1e8f7bebe35d), 2025-07-07).
- **당근페이**: 회원·뱅킹·머니·결제 프로젝트로 시작했고 서비스마다 DB가 있다. 코드 구조는 레이어드에서 헥사고날을 거쳐 도메인별 모듈의
  모노레포로 바뀌었다([백엔드 아키텍처가 걸어온 여정](https://medium.com/p/98615d5a6b06), 2026-01-15). 대외 기관 TCP 통신은 게이트웨이
  하나로 모았다([확장성 있는 TCP 통신 시스템](https://medium.com/p/981c230cdc77), 2024-08-01).
- **배민**: 결제플랫폼이 주문과 PG 사이에서 PG 연동을 중개한다
  ([결제는 계속된다](https://techblog.woowahan.com/15236/), 2023-12-19). 빌링은 결제 요청을 PG에 보내고 응답을 정리해 주문 시스템에
  넘긴다([빌링 시스템 장애](https://techblog.woowahan.com/2517/), 2017-01-20). 결제시스템팀과 정산시스템팀이 따로 있다
  ([정산시스템팀 소개](https://techblog.woowahan.com/2701/), 2020-11-20).
- **쿠팡**: 모놀리스에서 주문 하나가 결제·배송 요청을 긴 트랜잭션 하나로 처리해 한 단계만 실패해도 전체가 멈췄다. MSA로 바꾸며 주문
  이벤트를 사내 MQ로 넘기고, 끝나지 않은 메시지는 DLQ에 모아 복구 뒤 다시 처리한다
  ([How Coupang built a microservice architecture](https://medium.com/coupang-engineering/행복을-찾기-위한-우리의-여정-94678fe9eb61),
  2018-05-25).

## 승인과 멱등키

같은 요청이 두 번 와도 한 번만 처리한다. 요청마다 고유 키를 받고, 같은 키가 다시 오면 처음 응답을 돌려준다.

- **토스페이먼츠**: `Idempotency-Key` 헤더. 키는 요청하는 쪽이 만든다. 멱등키·API 키·URL·HTTP 메서드 조합으로 중복을 판단하고,
  처리 중이면 409, 같은 키에 본문이 다르면 422다([멱등성이 뭔가요?](https://www.tosspayments.com/blog/articles/dev-1), 2023-01-11).
- **네이버페이**: `X-NaverPay-Idempotency-Key`(64자 이내). 같은 키로 다시 요청하면 409와 함께 이전 응답을 그대로 돌려준다
  ([API 멱등성](https://docs.pay.naver.com/docs/common/idempotency)). 결과를 안내하기 전에 응답의 결제 금액을 가맹점 기대값과
  대조하는 것을 필수로 요구한다([보안 가이드](https://docs.pay.naver.com/docs/more-information/security)).
- **카카오페이**: 요청마다 `tx_key` 같은 유니크 값을 받고, 성공·실패로 확정된 요청이 다시 오면 같은 응답을 준다(msa-transaction).

## 결과를 모를 때

timeout은 실패가 아니라 "결과 모름"이다. 조회로 확정하고, 확정하지 못하면 취소한다.

- **토스페이먼츠**: 승인 요청이 timeout이면 카드사는 성공, 토스페이먼츠는 실패로 남을 수 있다. timeout 거래를 따로 저장하고 원천사에
  취소를 보내 상태를 맞춘다(망취소). 서버마다 timeout이 달라 응답과 실제 결과가 어긋난 일이 있어, 승인 서버의 최대 처리 시간에 맞춰
  상위 서버 timeout을 다시 정했다(payments-legacy-5).
- **카카오페이**: 결과를 성공·실패·알 수 없음(Unknown) 셋으로 나눠 Kotlin sealed class로 표현한다. Unknown이면 한 번 더 요청하고, 그래도
  모르면 Unknown으로 저장한다. 보상이 끝없이 이어지지 않게 재시도 횟수를 제한한다. 짧은 간격의 중복 도착, 취소가 결제보다 먼저 도착하는
  순서 역전도 예외로 다룬다(msa-transaction).
- **배민**: 장애 중 "출금은 됐는데 주문이 안 들어간" 건을 예전에는 다음 날 PG 데이터로 골라 배치로 취소했다. 지금은 실시간 결제 상태를
  조회해 1시간 안에 취소한다(결제는 계속된다).
- **네이버페이**: 승인·취소 호출 timeout을 60초 이상으로 두라고 안내하고, 최종 결과는 결제 내역 조회로 확인하게 한다
  ([단건 결제 승인](https://docs.pay.naver.com/docs/onetime-payment/payment/apply)).
- **당근페이**: 거래 요청이 timeout이면 처리 결과 조회로 원거래의 성공·실패를 확인한다(TCP 통신 시스템).

## 기록은 수정하지 않고 추가한다

- **토스페이먼츠**: 모든 승인을 공통 승인 테이블에 넣고 결제수단별 정보는 따로 둔다. "결제"(수단 미확정)와 "승인"(수단 확정)을 나눠 결제
  한 건에 수단 여러 개를 붙인다. 취소는 UPDATE에서 INSERT로 바꿨다. 불변성, 데드락 방지, 이력 추적이 이유다(payments-legacy-5).
- **네이버페이**: 원승인·전체취소·부분취소가 각각 별도 이력 행이다. 정산된 결제가 취소되면 원 행을 고치지 않고 "정산 후 취소" 행을 음수
  금액으로 추가한다([정산 개요](https://docs.pay.naver.com/docs/settlement/settlement-overview)).
- **배민**: 포인트를 Update·Delete 없이 Insert만 있는 도메인으로 만들고, 누락은 보정 행을 추가한다
  ([신규 포인트 시스템 전환기 #1](https://techblog.woowahan.com/2587/), 2018-10-12).
- **쿠팡**: 판매자 매출 내역이 주문(SALE)과 반품(REFUND) 행으로 나뉜다
  ([매출내역 조회](https://developers.coupang.com/ko/api/settlement/sales-detail-query)).
- 복식부기 원장은 여섯 곳 모두 공개 자료가 없다.

## 다른 시스템에 알리기

결제와 함께 "보낼 이벤트"를 저장하고 따로 발송한다. 중복은 반드시 생긴다고 보고 받는 쪽에서 거른다.

- **토스페이먼츠**: Kafka와 Outbox. Outbox 저장이 실패해도 결제는 실패시키지 않고, 재발송 배치와 로그 기반 복구로 다시 발행한다. 이벤트에
  DB 최신 상태와 같은 불변 데이터를 담아 소비자가 원장을 다시 조회하지 않게 하고, 헤더의 멱등키로 중복을 거른다(payments-legacy-5).
- **네이버페이**: 배포 중 리밸런싱으로 커밋 전 이벤트를 다시 소비해 중복 처리가 생겼고 배포마다 보정했다. exactly-once는 보장되지 않는다고
  적는다(카프카 리밸런싱).
- **카카오페이**: 지연 이체에서 Kafka로 보내기 전에 상태를 바꿔 다음 조회에 다시 잡히지 않게 하고, 레코드 키를 사용자 ID로 둬 같은 사용자
  건을 같은 소비자가 처리한다([지연이체 서비스 개발기](https://tech.kakaopay.com/post/ifkakao2024-delayed-transfer/), 2024-12-10).
- **토스페이먼츠 웹훅**: 이벤트 타입별 엔드포인트, exponential backoff 재시도, 전송 내역 조회와 수동 재전송, `webhook-signature` 서명.
  순서 보장과 상태 전이 규칙은 공개 자료가 없다([토스페이먼츠의 Open API 생태계](https://toss.tech/article/payments-legacy-4), 2025-11-28).

## 대사

- **배민**: 결제플랫폼 안의 대사 시스템이 PG가 다음 날 주는 결제 데이터와 플랫폼의 최종 상태를 비교한다(결제는 계속된다).
- **당근페이**: "충전액 총합 = 모계좌 입금액 총합"이 1원이라도 틀리면 그 1원을 찾을 때까지 다른 업무를 멈춘다. 대외 기관 통지는 일 단위
  파일로도 받아 빠진 통지를 찾는다([재무 결산 사례](https://medium.com/p/46c355b4dc41), 2024-12-19; TCP 통신 시스템).
- **토스페이먼츠**: 정산 시스템을 바꿀 때 옛 시스템과 새 시스템이 각자 계산한 정산 건을 비교하고, 다르면 옛 데이터를 쓰고 원인을 추적했다
  ([레거시 정산 개편기](https://toss.tech/article/payments-legacy-6), 2025-12-11).
- **쿠팡**: 상품 ID는 머지·분리로 바뀌어 정산 대사 키로 쓸 수 없고, 바뀌지 않는 최소 단위 ID를 키로 쓴다(매출내역 조회).
- 은행 지급 결과와 맞추는 대사는 여섯 곳 모두 공개 자료가 없다.

## 정산 계산과 날짜

- **거래마다 계산해 저장**: 토스페이먼츠는 합계만 저장하던 방식을 거래별 1:1 계산·저장으로 바꾸고, 계산 결과마다 당시 계약 설정 스냅샷을
  함께 저장한다. 수수료는 수수료율·고정 수수료·VAT 포함 여부로 계산한다(payments-legacy-6).
- **날짜를 나눈다**: 네이버페이는 결제일·정산 기준일·정산 예정일·정산 완료일을 따로 두고, 가맹점 유형에 따라 이용 완료일을 정산 기준일로
  쓴다([단건결제 예약](https://docs.pay.naver.com/docs/more-information/non-sdk-integration/onetime-payment-reserve)). 쿠팡은 매출인식일을
  구매확정일 또는 배송완료 + 7일로 둔다(매출내역 조회).
- **일부를 늦게 지급**: 쿠팡 주정산은 정산 대상액의 70%를 주고 30%는 유보해 나중에 준다. 지급액에서 전주에 생긴 손실(전주채권)과 정산
  차감을 뺀다([지급내역조회](https://developers.coupang.com/ko/api/settlement/settlement-detail-query)).
- **정산에 영향을 주는 설정 통제**: 카카오페이는 문서 전체 저장으로 수수료율이 옛 값으로 되돌아간 Lost Update를 겪고, 부분 업데이트로 그
  경로를 막았다([Spring Data MongoDB 가이드](https://tech.kakaopay.com/post/mongodb-nplus1-issue/), 2026-09-09).
- **금액 필드 이름**: 당근페이는 `totalAmount`처럼 포괄적인 이름을 금지하고 수수료 같은 원자 단위로 나눈다(아키텍처 여정).
- 수수료 반올림 규칙과 마감 뒤 들어온 거래 처리는 여섯 곳 모두 공개 자료가 없다. 정산 후 취소를 음수 행으로 다음 정산에 넣는 방식이 마감 뒤
  거래를 다루는 것으로 보인다(추론).

## 정산 배치

- 토스페이먼츠·카카오페이·네이버페이·배민이 Spring Batch를 쓴다.
- **실패 건만 다시 처리**: 토스페이먼츠는 수천만 건을 트랜잭션 하나로 처리하던 것을 거래별 상태 기록으로 바꿨다. Multi-threaded Step에서
  Reader가 스레드 안전하지 않아 중복·누락이 생겨, 데이터를 스레드별로 미리 나눠 준다(payments-legacy-6). 배민은 배치를 잘게 나눠 실패한
  지점부터 다시 돌린다([입사 후, 벌써 1년](https://techblog.woowahan.com/2632/), 2019-05-30).
- **offset 없는 읽기**: 카카오페이는 offset 페이징을 금지하고 마지막 id 다음부터 읽는다
  ([Batch Performance를 고려한 최선의 Reader](https://tech.kakaopay.com/post/ifkakao2022-batch-performance-read/), 2022-12-09). 배민도
  같은 방식으로 118.9만 건 처리를 55분에서 2분 27초로 줄였다([Spring Batch와 Querydsl](https://techblog.woowahan.com/2662/), 2020-02-05).
- **정확히 한 번 실행**: 토스페이먼츠는 K8s CronJob이 정확히 한 번 실행을 보장하지 않아 Jenkins로 배치를 돌린다(payments-legacy-6).
- **지급 주기**: 배민은 2019년 4월부터 일정산이고 휴일을 뺀 영업일마다 은행에 지급을 요청한다(정산시스템팀 소개).

## 외부 기관 장애 대비와 운영

- **다중화**: 배민은 카드 PG 3곳에 배분율을 두고 장애 난 PG를 빼며, 평소에도 트래픽을 나눠 이중화가 살아 있는지 확인한다(결제는 계속된다;
  [외부 시스템 장애에 대처하는 우리의 자세](https://techblog.woowahan.com/6447/), 2021-12-02). 당근페이는 VAN 장애 때 다른 VAN으로,
  출금 계좌가 정지되면 다른 계좌로 자동 전환한다([입사 후 비로소 알게 된 것들](https://medium.com/p/09a7620c0404), 2023-10-06).
- **가짜 PG**: 배민은 요청값으로 응답 결과와 지연을 지정하는 가짜 PG 서버로 부하·장애 테스트를 한다
  ([결제 시스템 성능, 부하, 스트레스 테스트](https://techblog.woowahan.com/2572/), 2018-05-08).
- **알림**: 배민은 실패율 상승, 같은 에러 반복, 승인 비중 하락에 알림을 건다(결제는 계속된다).
- **운영 환경 점검**: 네이버페이는 결제부터 취소까지 시나리오를 운영 환경에서 주기적으로 돌려 실패 단계를 알린다
  ([nTAMS](https://medium.com/naverfinancial/ntams-네이버페이-결제-모니터링-시스템-30e2b899aef2), 2022-11-28).
- **전환**: 토스페이먼츠는 결제창을 새 시스템으로 바꿀 때 가맹점·기능 단위로 나눠 전환했다
  ([결제창 시스템 전면 재작성하기](https://toss.tech/article/payments-legacy-2), 2025-10-22).

## 언어와 스택

| 회사 | 결제·정산 스택 |
| --- | --- |
| 토스페이먼츠 | 목표 스택 Kotlin + Spring Boot. 원장 MySQL + JPA, 정산 Spring Batch + Spring JDBC, Kafka + Outbox, Jenkins(payments-legacy-1·5·6) |
| 카카오페이 | 새 프로젝트는 대부분 Kotlin. 온라인 결제 Kotlin + JPA + 코루틴, 정산 Spring Batch + Exposed, MySQL·MongoDB·Kafka |
| 네이버페이 | Kotlin + Spring Boot. 카드 매입·정산 배치는 Kotlin 2.3, Spring Boot 4.0.1, Spring Batch 6, Spring Data JDBC, Kotest([Spring Batch 6 업그레이드 기록](https://medium.com/naverfinancial/composite-pk에서-시작된-spring-boot-4-spring-batch-6-업그레이드-기록-6bfc2e2cb65b), 2026-05-11) |
| 배민 | 배민페이플랫폼팀은 Kotlin이 주 언어이고 2018년 Java 포인트 시스템을 2025년 Kotlin으로 옮겼다([Kotlin으로 환승연애](https://techblog.woowahan.com/22586/), 2025-07-22). 정산은 Spring Batch + JPA |
| 당근페이 | Kotlin, Spring Boot, JPA, 코루틴, MySQL, Redis. 결산은 Spring Batch에서 Airflow + dbt + Redshift로 옮겼다(재무 결산 사례) |
| 쿠팡 | 결제 쪽 공개 자료 없음 |

## 공개 자료가 없는 것

복식부기 원장, 수수료 반올림 규칙, 마감 뒤 들어온 거래의 처리 규칙, 은행 지급 결과 대사, 결제 상태 전이 전체 목록. 이 부분은 회사 근거 없이
일반 설계로 정하고, 문서에 그렇게 적는다.
