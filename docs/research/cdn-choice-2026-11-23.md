# CDN 고르기: CloudFront·Cloudflare와 다른 후보(2026-11-23)

좌석 배치도·공연장 레이아웃을 앞단에서 응답하게 할 때([설계](../plans/cdn-public-gets.md)) 어느 CDN을, 어느 범위에 둘지 정한 근거다.
금액은 전부 추정이고 계산 근거를 함께 적는다. 공식 문서·가격표가 아닌 것은 "관찰" 또는 "추정"으로 표시한다.

## 결론

- **CloudFront**를 쓰고, `oneticket.site` **전체**를 그 뒤에 둔다(두 경로만 캐시). FE를 고치지 않고 실사용자와 측정이 같은 경로로 배치도를
  CDN에서 받는 방법이 이것뿐이다.
- 가장 큰 이유는 측정 요청이 앞단에서 걸러지지 않는 것이다. 그다음은 서울 엣지 응답, 원본(ALB)과 같은 회사라 원본 → CDN 전송 무료,
  AWS 원본 앞의 흔한 구성이라는 점이다.
- 대가는 측정 비용이다. 전부하 1시간에 CloudFront 약 54달러, Cloudflare 최대 약 23달러다. 매달 CloudFront 무료 한도(약 1시간분) 안에서
  측정하고, 넘으면 아래 "범위"의 B1을 다시 본다.

## 고르는 기준

web.dev는 성능을 먼저 보고 기능·요금·지원·도입 난이도를 함께 보라고 정리한다([Content delivery networks](https://web.dev/articles/content-delivery-networks)).
이 저장소 조건으로 옮기면 다음 순서다.

1. **원본과 같은 회사인가.** 같은 회사면 원본 → CDN 전송이 무료다(CloudFront ↔ AWS, 네이버 Global Edge ↔ 네이버 Object Storage). 다른 회사
   CDN이면 AWS가 인터넷 송신 요금(서울 GB당 0.126달러, 매월 계정 전체 100GB 무료)을 따로 받는다.
2. **한국에서 가까운 서버가 응답하나.**
3. **측정 요청이 걸러지지 않나.** Gatling 부하기는 AWS IP 하나에서 초당 약 2,600건을 일정 간격으로 보내고 JavaScript를 실행하지 않아, 봇·DDoS
   판정에 걸리기 쉽다.
4. **요금 구조:** 전송량, 요청 수, 무료 한도, 최소 금액.
5. **기능:** 도메인 전체를 넣으면 WebSocket(`/ws/**`)이 지나가야 한다. 경로별 캐시 규칙, 캐시 키에 `Origin` 넣기.

## 후보 비교

조건: 370 u/s로 1시간, `oneticket.site` 전체를 CDN 뒤에 둠.

| | CloudFront | Cloudflare 무료 | Bunny | Fastly |
| --- | --- | --- | --- | --- |
| 원본 → CDN 전송 | 무료 | AWS 송신 GB당 0.126달러 | 같음 | 같음 |
| 응답 위치(관찰, 사무실 PC) | 서울(`ICN57`) 3/3 | 홍콩 2, 도쿄 1 | 서울 PoP 있음(공지) | 확인 못 함 |
| 단가 | GB당 0.120 + 1만 요청당 0.012 | CDN 0원 | 아시아 GB당 0.03, 요청 무료 | 한국 GB당 0.28 + 1만 요청당 0.01 |
| 1시간 요금(추정) | 약 54달러 | 최대 약 23달러(AWS 송신만) | 최대 약 34달러 | 약 100~130달러 |
| 월 무료 | 요청 1천만·전송 1TB | AWS 송신 100GB | 확인 못 함 | 100GB·요청 100만 |
| WebSocket | 자동 지원 | 모든 플랜 지원 | 존마다 켬, 동시 연결 기본 500·최대 25,000 | 유료 계정에서 지원팀 요청 |
| 측정 요청 걸러짐 | WAF를 안 붙이면 HTTP 요청을 거르지 않음 | HTTP 계층 DDoS 방어가 자동으로 켜짐 | 확인 못 함 | 확인 못 함 |

- Akamai·국내 CDN(네이버 클라우드, NHN)은 요금이 비공개이거나 계약제이고, AWS 원본이면 송신 요금이 그대로 붙어 대상에서 뺐다.
- Fastly는 한국 단가가 CloudFront의 두 배가 넘는다. Bunny는 동시 WebSocket 연결 한도가 측정 규모(370 u/s × 연결 유지 60초면 약 22,000,
  유지 시간은 추정)에 가깝다.
- Cloudflare 무료가 서울 밖에서 응답한 원인은 확인하지 못했다. 같은 시각 Cloudflare 뒤의 `nol.yanolja.com`은 서울(`ICN`)이 응답했으므로
  요금제 차이로 추정한다. 한국 통신사 경로 때문이라는 Cloudflare 지원팀 답변 사례도 있다([gist](https://gist.github.com/premist/e7bc1f3892c9643b08ba)).

### 금액 계산 근거

- 사용자당 전송량: 2026-11-20 운영 측정의 ALB `processed_bytes ÷ request_count`가 요청당 36~42KB(10분 구간 4개, 평균 약 90 u/s)다. 사용자당
  요청 약 7번이라 약 250~290KB, 1시간(사용자 133만 명)에 약 360GB다. 좌석 알림은 사용자 수의 제곱에 가깝게 늘어(
  [core-cpu-per-user](../plans/core-cpu-per-user.md)) 370 u/s에서는 더 클 수 있다.
- 캐시되는 몫: 배치도 약 134KB. 레이아웃 크기는 재지 않았다. 나머지 최대 약 136KB/사용자가 캐시되지 않는다.
- CDN이 없을 때: 부하기와 ALB가 같은 리전이라 지역 전송 GB당 0.01달러 양방향, 1시간 약 7달러다.
- 단가 출처: [CloudFront](https://aws.amazon.com/cloudfront/pricing/), [AWS 서울 전송 가격표](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AWSDataTransfer/current/ap-northeast-2/index.json)
  (2026-11-19 게시본), [EC2 전송 무료 100GB](https://aws.amazon.com/ec2/pricing/on-demand/), [Cloudflare 요금 발생 방식](https://developers.cloudflare.com/billing/understand/how-charges-accrue/),
  [Bunny](https://bunny.net/docs/cdn/pricing.md), [Fastly](https://www.fastly.com/pricing).

## 범위: 도메인 전체(A)냐 두 API만(B)이냐

CDN은 주소(호스트) 단위로 켜고 끈다. DNS는 경로를 모르므로 같은 주소 안의 일부 경로만 CDN에 태우는 방법은 둘이다.

- **A(채택):** 주소 전체를 CDN 뒤에 두고 CDN 안에서 경로로 나눈다. FE·Gatling 수정 없음.
- **B:** 캐시할 API를 다른 주소(예: `public.oneticket.site`)로 옮기고 그 주소만 CDN에 태운다. 그 주소를 부르는 FE(`getSeatMap`,
  `getVenueLayout`)와 Gatling(`CoreBookingFlow`의 두 요청)을 고쳐야 한다. ticket-queue의 `/state`가 이 방식이다
  (ticket-queue 저장소 `docs/cloudflare-state-api-cache.md`). queue는 FE가 queue를 부르지 않아 수정 비용이 없었다.

| | A(지금) | B1: 별도 주소 + CloudFront | B2: 별도 주소 + Cloudflare |
| --- | --- | --- | --- |
| FE 수정 | 없음 | 호출 2곳·환경 변수 | 같음 |
| 측정 전후 비교 | 모든 요청에 CloudFront 구간이 생김 | 두 API만 바뀜 | 두 API가 Cloudflare를 거침(초당 약 740건) |
| 장애 범위 | 화면·모든 API·WebSocket | 두 API | 두 API |
| 1시간 요금(추정) | 약 54달러 | 약 28달러 | 약 4달러 |
| 응답 위치 | 서울 | 서울 | 홍콩·도쿄 |

- B를 고르면 인증서(us-east-1 ACM)에 새 이름을 넣고, `dns.tf`에 레코드를 추가한다. FE가 쿠키를 보내므로(`credentials: 'include'`) Core가
  `Origin`마다 CORS 헤더를 다르게 붙이고, 캐시 키에 `Origin`이 있어야 한다.
- 측정만 CDN 주소를 쓰고 FE는 그대로 두는 안은 뺐다. 실사용자는 배치도 몫 Core CPU(약 8%)를 그대로 써서, 측정 숫자가 실제보다 높게 나온다.

## NOL 인터파크의 앞단(관찰)

2026-11-23 사무실 PC에서 각 주소 첫 페이지의 응답 헤더를 봤다. 좌석 API는 2026-11-09 관찰([interpark-booking](interpark-booking-2026-11-09.md))이다.

| 주소 | 역할 | 앞단 | 캐시 |
| --- | --- | --- | --- |
| `nol.yanolja.com`, `accounts.yanolja.com` 등 | 페이지·로그인 | Cloudflare(서울) | 안 함(`DYNAMIC`), 봇 검사 스크립트 |
| `tickets.interpark.com` | 대기열·좌석 API·결제 화면 | CloudFront(서울) | API·화면 안 함(`no-store`, `Miss`) |
| `nol.interpark.com`, `poticket.interpark.com` | 티켓 진입, 개편 전 예매창 | CloudFront(서울) | 안 함 |
| `assets.yanolja.com`, `yaimg.yanolja.com` | 빌드 파일·글꼴 | CloudFront(서울), 원본 S3 | 함(`Hit`, 며칠~40일) |
| `www.yanolja.com`, `www.interpark.com` | 넘겨주기 | 없음(ALB) | - |
| `ticket.interpark.com`, `ticketimage.interpark.com` | 옛 주소, 포스터 | 흔적 없음(`nginx`) | 확인 못 함 |

읽은 것(추정):

- 예매 흐름에서 쓰는 주소는 거의 전부 CDN 뒤에 있고, 캐시하는 것은 정적 파일뿐이다. CDN을 캐시보다 정문(공격 방어, 봇 차단 위치, 사용자 쪽
  TLS 연결 처리)으로 쓴다. AWS Shield Standard는 CloudFront 뒤 원본에 네트워크 계층 방어를 자동으로 준다
  ([문서](https://docs.aws.amazon.com/waf/latest/developerguide/ddos-standard-summary.html)).
- Cloudflare는 yanolja.com 페이지·로그인 앞(봇 검사), CloudFront는 AWS 원본(S3·ALB) 앞에 있다. interpark.com에는 Cloudflare가 없어, 역할
  분담에 회사·도메인 이력도 섞인 것으로 보인다.
- CDN이 없는 주소는 넘겨주기 전용이나 옛 주소라 캐시할 것이 없고 오픈 순간 몰리지 않는다.
- 공식 자료(기술 블로그, 고객 사례)는 찾지 못했다. AWS의 인터파크 사례는 데이터 분석 내용이다.

## 봇·DDoS 방어 차이

| | Cloudflare 무료 | CloudFront |
| --- | --- | --- |
| 자동 | DDoS 방어: 네트워크 + HTTP 요청 계층([문서](https://developers.cloudflare.com/ddos-protection/)) | DDoS 방어: 네트워크 계층만(Shield Standard) |
| 봇 차단 | Bot Fight Mode, 무료지만 켜야 함. WAF 규칙으로 조정 불가([문서](https://developers.cloudflare.com/bots/get-started/bot-fight-mode/)) | AWS WAF + Bot Control, 유료로 붙여야 함([요금](https://aws.amazon.com/waf/pricing/)) |

HTTP 계층 자동 방어가 측정 요청을 공격으로 볼 수 있어 `oneticket.site`는 Cloudflare 프록시를 끄고([E-10](../plans/scale-out-decisions.md)),
CloudFront에도 WAF를 붙이지 않는다. 실사용자를 받으면 봇 차단을 붙이고, 측정 때는 끄거나 부하기를 예외로 둔다.

## CloudFront 부하 시험 주의

CloudFront 문서는 여러 지역에서, 클라이언트마다 DNS를 따로 조회해 보내라고 권한다. 한 곳에서 한 번 조회한 IP로만 보내면 엣지 서버 일부에
몰린다. Origin Shield를 켠 원본에는 부하 시험을 하지 않는다([문서](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/load-testing.html)).
부하기 한 대로 재므로 측정 때 CloudFront 구간 지연을 따로 본다.

## 확인 못 한 것

- 부하기(AWS 서울)에서 각 CDN이 어느 엣지로 응답하는지.
- 레이아웃 응답 크기, 370 u/s에서 사용자당 전송량.
- CloudFront 정액제가 한도를 넘으면 어떻게 되는지, 정액제 Free·Pro에서 사용자 캐시 정책을 쓸 수 있는지(문서가 자동화 확인에 막힘).
- Cloudflare 무료 플랜에서 캐시 키에 `Origin`을 넣을 수 있는지.
