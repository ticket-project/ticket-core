# 공연별 공개 GET을 CloudFront에서 응답하기

## 무엇을 왜

좌석 배치도(`GET /api/v1/shows/{showId}/seats`)와 공연장 레이아웃(`GET /api/v1/shows/{showId}/venue-layout`)을 `oneticket.site` 앞의
CloudFront가 60초 동안 대신 응답한다. 두 API는 인증과 무관하고(permitAll) 본문이 공연 ID로만 정해져, 사람마다 다른 값이 없다.

2026-11-20 운영 측정(340~370 u/s)에서 두 요청은 Core CPU의 약 7.9%(배치도 4.4%, 레이아웃 3.5%)였다. 본문은 Core 안에서 이미
공연별로 10분 재사용하므로 이 CPU는 거의 전부 요청마다 반복되는 처리(Tomcat, 보안 필터, 응답 쓰기, 추적)다. 그래서 요청이 Core까지 오지
않게 하는 것이 그 처리를 줄이는 가장 큰 방법이다. 근거는 [진행 계획](core-cpu-ab-plan.md)의 "근거: 11-20 데워진 구간 CPU 순위" 절이다.

## 구조

```text
사용자·측정 도구 ─HTTPS─▶ CloudFront(oneticket.site) ─HTTPS─▶ origin.oneticket.site = ALB ─▶ FE·Core
                          └ /api/v1/shows/*/seats, /api/v1/shows/*/venue-layout 만 60초 캐시
```

- CloudFront 배포·us-east-1 인증서·정책은 Terraform 밖에서 한 번 만들어 늘 켜 둔다. 요청이 없으면 요금이 없다.
- DNS는 [`dns.tf`](../../ops/terraform/dns.tf)가 관리한다. `oneticket.site`는 늘 CloudFront를 가리키고, `origin.oneticket.site`는 켤 때
  그때 만든 ALB를 가리키게 만들고 끌 때 지운다. 꺼진 동안에는 CloudFront가 원본에 닿지 못해 오류를 낸다. ALB는 켤 때마다 새로 만들어져
  주소가 바뀌므로 CloudFront는 이 고정 이름으로 닿는다.
- 나머지 요청(FE 화면, 다른 API, WebSocket)은 캐시 없이 받은 헤더 그대로 ALB로 간다.

## 정한 것

| 항목 | 정한 값 | 이유 |
| --- | --- | --- |
| 앞단 | CloudFront | Cloudflare 프록시는 측정 요청이 봇 차단·지연 없이 ALB에 닿게 하려고 `oneticket.site`에서 꺼 두었다([E-10](scale-out-decisions.md)). CloudFront는 AWS 원본에서 가져오는 전송이 무료다. 다른 후보와의 비교는 [CDN 고르기](../research/cdn-choice-2026-11-23.md) |
| 범위 | `oneticket.site` 전체를 CloudFront 뒤로 | 주소가 그대로라 FE와 측정 도구를 고치지 않는다. 대신 모든 요청이 CloudFront 요금 대상이다 |
| 캐시 시간 | 60초. Core가 `Cache-Control: max-age=60, public`을 보낸다 | 이 헤더가 있으면 Spring Security가 `no-store`를 붙이지 않는다. Core 10분 재사용과 합쳐 배치·레이아웃 변경은 최대 약 11분 늦게 보인다 |
| 캐시 키 | 경로, `Origin`, gzip 여부 | Core가 CORS 헤더를 요청 Origin마다 다르게 붙인다. 쿼리 문자열은 쓰지 않는다 |
| 넘기지 않는 것 | `Authorization`, 쿠키 | 두 API는 인증을 보지 않는다. 넘기면 캐시 키가 사람마다 갈린다 |
| 오류 응답 | 5xx는 캐시하지 않음 | 과부하로 난 503이 10초 동안(기본값) 다른 사용자에게 나가지 않게 한다 |
| 요금제·보안 | 종량제, WAF 없음 | 정액 무료 플랜은 요청이 월 100만 건이라 측정 몇 분에 넘는다. WAF는 월 약 14달러이고 측정 요청을 막을 수 있다 |

## CloudFront 설정값

다시 만들 때 이 값을 그대로 쓴다. 바꾸면 이 표도 고친다.

| 대상 | 값 |
| --- | --- |
| 배포 | `EJOPHMIO77QH5`(`dm1jnmdr3gn66.cloudfront.net`), 이름 `ticket-oneticket-site`, 대체 도메인 `oneticket.site`, 모든 엣지, IPv6 켬, HTTP/2 |
| 인증서 | us-east-1 ACM `oneticket.site`(DNS 검증, 검증 CNAME은 ALB 인증서와 같은 Cloudflare 레코드), SNI, `TLSv1.2_2021` |
| 오리진 | `origin.oneticket.site`, HTTPS만(443, TLSv1.2), 시간 초과 기본값(연결 10초, 응답 30초, 유지 5초), Origin Shield 끔 |
| 기본 동작 | HTTP → HTTPS 리디렉션, 모든 메서드, 캐시 정책 `Managed-CachingDisabled`, 원본 요청 정책 `Managed-AllViewer` |
| 동작 0·1 | `/api/v1/shows/*/seats`, `/api/v1/shows/*/venue-layout`: GET·HEAD·OPTIONS(캐시는 GET·HEAD), 자동 압축 끔(Core가 gzip을 미리 만든다), 캐시 정책·원본 요청 정책 `ticket-public-get` |
| 캐시 정책 `ticket-public-get` | TTL 최소 0·기본 60·최대 600초, 키 헤더 `Origin`, 쿼리·쿠키 없음, Gzip 켬·Brotli 끔 |
| 원본 요청 정책 `ticket-public-get` | 헤더 `Host`(ALB 인증서 검증), `Access-Control-Request-Method`·`Access-Control-Request-Headers`(다른 Origin의 preflight), 쿼리·쿠키 없음 |
| 오류 페이지 | 500·502·503·504 캐시 최소 TTL 0 |

## 요금

공식 요금표(2026-11-23 확인, [pay-as-you-go](https://aws.amazon.com/cloudfront/pricing/pay-as-you-go/)):

- 매달 무료: 인터넷 전송 1TB, 요청 1천만 건.
- 한국 엣지: HTTPS 요청 1만 건당 0.0120달러, 전송 GB당 0.120달러(1TB 다음 9TB).
- AWS 원본(ALB)에서 CloudFront로 오는 전송은 무료다.

측정에 쓰면(370 u/s, 사용자당 요청 약 7번, 추정): 요청이 시간당 약 950만 건, 전송이 시간당 약 360GB다. 전송량은 2026-11-20 운영
측정의 ALB 바이트에서 잡은 사용자당 약 270KB다(배치도 약 134KB와 좌석 알림·주문 응답 등, 계산은 [CDN 고르기](../research/cdn-choice-2026-11-23.md)).
무료 한도는 전부하로 요청 약 1시간, 전송 약 2.8시간 분이다. 넘으면 전부하 1시간에 약 54달러(요청 약 11달러 + 전송 약 43달러)다.

## 측정에 미치는 영향

- 두 요청은 대부분 Core에 닿지 않는다. 측정 도구(`run-step`)가 Core 지표에서 읽는 요청별 값(`coreRequests`)에서 두 경로가 거의 사라진다.
  판정은 Gatling 쪽 응답으로 하므로 그대로다.
- 모든 요청이 CloudFront를 한 번 더 거친다. 늘어나는 지연은 측정 결과로 확인한다.

## 확인

1. 켠 뒤 같은 요청을 두 번 보낸다. 두 번째 응답에 `x-cache: Hit from cloudfront`와 `age`가 있어야 한다.

   ```bash
   curl -s -o /dev/null -D - -H 'Accept-Encoding: gzip' https://oneticket.site/api/v1/shows/<showId>/seats
   ```

2. 다른 API와 WebSocket 연결(`/ws/websocket`)이 그대로 되는지 본다.
3. 03-3 측정에서 두 요청의 Core CPU 몫이 0에 가까운지, 사용자당 CPU가 약 8% 줄었는지 본다.

## 결과(2026-11-23 운영 측정)

자세한 근거는 gatling-test [측정 일지](https://github.com/ticket-project/gatling-test/blob/master/docs/capacity-log/2026-11-23-prod-ecs-core2-cdn.md)다.
11-20과 같은 조건(Core 2대, 03-3, A2, 프로파일러 켬)이고 Core는 `9a6dc86f`다.

- Core가 받은 두 요청은 실행마다 1~4건이다. 11-20 370 u/s는 각 11,100건이었다.
- 두 요청이 쓰던 CPU는 사용자당 0.70ms(11-20 Core CPU의 7.8%)로, 위 예상(7.9%)과 같다. 같은 370 u/s끼리의 −26%(8.7 → 6.4ms)는 11-20의 370이
  한계 직전이라 부푼 값이고, 포화 정도가 비슷한 구간끼리는 −17%다(나머지는 JIT 예열 차이와 주문 생성 재설계 몫).
- 30초 C는 370 → 500(+35%)이다. CPU 감소로 약 +24%, 한계에서 Core가 쓴 CPU가 3.2 → 3.5코어로 늘어 약 +9%다. 11-20에는 응답이 큰 이 두 조회가
  판정 기준(p95 500ms)에 먼저 닿았는데, CloudFront가 답하게 되면서 다른 요청이 기준에 닿을 때까지 Core를 더 쓸 수 있게 됐다.
- 500에서 CPU 대기가 최대 65~74%이고 510은 포화해, 다음 한계도 Core CPU다.
- 모든 요청이 CloudFront를 거치므로 CloudFront 요청 수는 API·WebSocket 연결 전부다. 실행 33번(예열 포함) 하루 측정이 요청 약 217만 건,
  전송 85.5GB였다(무료 한도의 21.7%, 8.5%).
- 포화 중 기술 실패는 CloudFront의 502로 나왔다. ALB 오류 지표는 0이라 어느 쪽이 연결을 끊었는지는 미확인이다(일지 P-059).
- 부하 발생기(c6i.xlarge) 한 대는 370 u/s에서 CPU가 차서, 두 대로 나눠 쟀다(일지 P-057).

## 되돌리기

`dns.tf`에서 `apex`의 `target`을 `alb`로 바꾸고 apply하면 `oneticket.site`가 다시 ALB를 바로 가리킨다. Core의 캐시 헤더는 남겨도
동작에 영향이 없다(브라우저가 60초 재사용할 뿐이다). 배포를 지울 때는 CloudFront 콘솔에서 끈 뒤 삭제한다.

## 하지 않은 것

- ALB를 CloudFront에서만 받게 막기: `queue`, `queue-state` 주소가 ALB를 바로 쓰므로 지금은 막지 않는다.
- 다른 공개 GET 캐시: 공연 목록·상세는 이번 측정 시나리오에서 몫이 작아 넣지 않았다. 넣을 때는 사람마다 같은 응답인지부터 본다.
