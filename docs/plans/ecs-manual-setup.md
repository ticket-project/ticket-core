# ECS 손 구성 순서

작성 2026-11-16. ECS 전환(scale-out-decisions [E 절](scale-out-decisions.md#e-ecs-전환2026-11-13))을 **한 번은 콘솔에서 손으로**
만들어 실제로 동작시키고, 그 설정을 Terraform으로 가져오기 위한 순서다. 무엇을 왜 고르는지는 E 절이 원본이고, 이 문서는
"어디서 무엇을 누르고 무슨 값을 넣나"만 적는다.

## 흐름

1. **손으로 만들기**(아래 A~I)
2. **동작 확인**(J-1·J-2)
3. **정리**(J-3): 요금이 나가는 것(💰)만 지우고 무료인 것은 남긴다.
4. **Terraform으로 가져오기**(마지막 절): `import` 블록 + `terraform plan -generate-config-out`으로 실제 설정이 담긴 코드를
   만든다.
5. 코드를 정리하고 `plan`에서 바꿀 것 0개를 확인한 뒤, `on=false` → `on=true`로 Terraform이 새로 만든 것으로도 동작하는지 본다.

## 시작 전에

- **0단계에서 확인한 것(2026-11-16)**: RDS·지금 EC2·부하 발생기가 모두 기본 VPC(`172.31.0.0/16`)에 있다. RDS는 2c, 비공개다.
  계정 vCPU 한도는 32다. AWS CLI는 IAM 사용자로 로그인했고, Terraform 1.17.1이 설치됐고, Cloudflare 토큰(`oneticket.site`
  DNS 편집 + Zone 읽기)은 PC 환경 변수 `CLOUDFLARE_API_TOKEN`에 있다. Datadog 연동 역할은 ECS·Auto Scaling·ACM·S3 읽기 권한이 있다.
- **리소스 ID 기록**: 이 저장소는 공개라 계정 ID·리소스 ID를 이 문서에 적지 않는다. 만들 때마다 ID를 git 밖(작업 폴더
  ticket-workspace의 local-env 폴더, 파일 ecs-manual-ids.md)에 적는다. Terraform으로 가져올 때 이 ID가 필요하다. 아래 문서의 `<계정ID>` 같은 자리는 그 값으로
  바꿔 쓴다.
- **💰 = 켜 둔 동안 요금**: NAT Gateway, ElastiCache, ALB, EC2 서버. 전부 켜 두면 시간당 약 0.3~0.5달러(추정)다. 작업을 끝낼 때
  J-3으로 지운다.
- **리전**은 서울(`ap-northeast-2`), 이름은 `ticket-`으로 시작한다.

## A. 네트워크(VPC·EC2 콘솔)

**A-1. 비공개 서브넷 2개**: VPC → 서브넷 → 서브넷 생성, VPC는 기본 VPC.

| 이름 | 가용 영역 | IPv4 CIDR |
| --- | --- | --- |
| `ticket-ecs-private-2c` | ap-northeast-2c | `172.31.80.0/20` |
| `ticket-ecs-private-2a` | ap-northeast-2a | `172.31.96.0/20` |

"퍼블릭 IPv4 주소 자동 할당"은 꺼 둔다(기본값).

**A-2. 💰 NAT Gateway**: VPC → NAT 게이트웨이 → 생성. 이름 `ticket-nat`, 서브넷은 기본 VPC의 **2c 공개 서브넷**
(`172.31.32.0/20`), 연결 유형 퍼블릭, **탄력적 IP 할당**. NAT ID와 탄력적 IP 할당 ID를 기록한다.

**A-3. 경로 표**: VPC → 라우팅 테이블 → 생성 `ticket-ecs-private-rt`(기본 VPC).
1. 라우팅 편집: `0.0.0.0/0` → NAT 게이트웨이 `ticket-nat`
2. 서브넷 연결 편집: A-1의 두 서브넷

**A-4. S3 게이트웨이 엔드포인트(무료)**: VPC → 엔드포인트 → 생성. 서비스 `com.amazonaws.ap-northeast-2.s3`의 **Gateway**
유형, 라우팅 테이블 `ticket-ecs-private-rt`. ECR 이미지 데이터가 NAT를 거치지 않게 한다(E-11-1).

**A-5. 보안 그룹**: EC2 → 보안 그룹 → 생성(기본 VPC). 나가는 규칙은 기본값(전부 허용) 그대로 둔다.

| 이름 | 들어오는 규칙 |
| --- | --- |
| `ticket-alb-sg` | 80, 443 ← `0.0.0.0/0` |
| `ticket-ecs-host-sg` | 없음(서버 접속은 Session Manager) |
| `ticket-core-task-sg` | 8080 ← `ticket-alb-sg` / 8080 ← `ticket-ecs-host-sg`(Datadog이 `/actuator/prometheus` 읽기) / 8080 ← 부하 발생기 보안 그룹(측정 도구) |
| `ticket-queue-task-sg` | 8090 ← `ticket-alb-sg` / 8090 ← `ticket-ecs-host-sg` |
| `ticket-scheduler-task-sg` | 없음 |
| `ticket-fe-task-sg` | 3000 ← `ticket-alb-sg` |
| `ticket-redis-sg` | 6379 ← `ticket-core-task-sg`, `ticket-queue-task-sg`, `ticket-scheduler-task-sg` |

**A-6. RDS 보안 그룹**: 지금 RDS에 붙은 보안 그룹에 들어오는 규칙 **5432 ← `ticket-core-task-sg`를 추가**한다. 기존 규칙은 지우지
않는다.

## B. 이미지 저장소(ECR)

**B-1. 저장소 3개**: ECR → 프라이빗 리포지토리 생성 → `ticket-be`, `ticket-queue-api`, `ticket-queue-scheduler`. 각 저장소의
수명 주기 정책에 "이미지 10개 초과분 만료" 규칙을 둔다.

**B-2. 지금 운영 이미지 옮기기(PowerShell)**: Docker Hub 각 저장소의 Tags에서 **가장 최근 태그(커밋 해시)**를 확인해 넣는다.

```powershell
aws ecr get-login-password --region ap-northeast-2 | docker login --username AWS --password-stdin <계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com
docker pull <Docker Hub 계정>/ticket-be:<커밋>
docker tag <Docker Hub 계정>/ticket-be:<커밋> <계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com/ticket-be:<커밋>
docker push <계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com/ticket-be:<커밋>
```

`ticket-queue-api`, `ticket-queue-scheduler`도 같은 방식이다. FE는 Docker Hub 공개 저장소 `ticket-fe:latest`를 그대로 받는다(E-11-2).
지금 이미지에는 Tomcat 연결 유지 75초(E-9)와 queue `no-store` 헤더가 아직 없다. 리허설 중 가끔 502가 보이면 이 때문일 수 있다.

## C. 비밀값(SSM)

**C-1. 값 확인**: 지금 값은 Core 서버의 `core-api.env.txt`, queue 서버의 `/home/ubuntu/ticket-queue/.env`에 있다. 옛 서버를 잠깐
켜서 본다.

**C-2. 넣기**: 값이 PowerShell 기록 파일에 남지 않게 숨김 입력으로 넣는다. 아래를 PowerShell에 붙여 넣으면 이름마다 값을 묻는다.

```powershell
$names = @(
  "/ticket/prod/shared/JWT_SECRET",
  "/ticket/prod/shared/ADMISSION_TOKEN_SECRET_KEY",
  "/ticket/prod/core/SPRING_DATASOURCE_PASSWORD",
  "/ticket/prod/core/KAKAO_CLIENT_SECRET",
  "/ticket/prod/core/KAKAO_ADMIN_KEY",
  "/ticket/prod/core/GOOGLE_CLIENT_SECRET",
  "/ticket/prod/core/OAUTH2_REQUEST_COOKIE_KEY",
  "/ticket/prod/queue/QUEUE_TOKEN_SECRET",
  "/ticket/prod/datadog/DD_API_KEY"
)
foreach ($n in $names) {
  $s = Read-Host -AsSecureString "$n 값"
  $v = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))
  aws ssm put-parameter --region ap-northeast-2 --name $n --type SecureString --value $v --overwrite | Out-Null
  Write-Host "저장: $n"
}
```

`JWT_SECRET`은 Core가 발급한 로그인 토큰을 queue가 검증하므로 Core·queue가 같은 값이어야 한다. `ADMISSION_TOKEN_SECRET_KEY`도 둘이
같아야 한다(E-7).

**C-3. Redis 주소**는 E-4에서 `String` 형식으로 넣는다.

## D. 권한(IAM)

**D-1. 서버 역할** `ticket-ecs-instance-role`: IAM → 역할 → 역할 생성 → 신뢰할 엔터티 "AWS 서비스 / EC2" → 정책
`AmazonEC2ContainerServiceforEC2Role`, `AmazonSSMManagedInstanceCore`.

**D-2. 실행 역할**: 역할 생성 → "AWS 서비스 / Elastic Container Service / Elastic Container Service Task" → 관리형 정책
`AmazonECSTaskExecutionRolePolicy`를 붙이고, 인라인 정책으로 읽을 SSM만 허용한다([부록 1](#부록-1-실행-역할-인라인-정책)).

| 역할 | 읽을 수 있는 SSM |
| --- | --- |
| `ticket-core-exec` | `/ticket/prod/shared/*`, `/ticket/prod/core/*` |
| `ticket-queue-exec` | `/ticket/prod/shared/*`, `/ticket/prod/queue/*` |
| `ticket-scheduler-exec` | `/ticket/prod/queue/REDIS_HOST` 하나만(API 비밀값을 받지 않는다, ticket-queue 규칙) |
| `ticket-dd-exec` | `/ticket/prod/datadog/*` |

FE는 공개 이미지를 받고 비밀값이 없어 실행 역할이 필요 없다.

## E. 💰 Redis(ElastiCache)

**E-1. 서브넷 그룹** `ticket-cache-subnets`: ElastiCache → 서브넷 그룹 → 생성, A-1의 두 서브넷.

**E-2. 파라미터 그룹** `ticket-valkey-noeviction`: Valkey 패밀리(캐시와 같은 버전), `maxmemory-policy` = `noeviction`.

**E-3. 캐시 2개**: ElastiCache → Valkey 캐시 → 생성 → **노드 기반으로 직접 설계**(Serverless 아님), 클러스터 모드 **비활성화**.

| 항목 | 값 |
| --- | --- |
| 이름 | `ticket-core-redis`, `ticket-queue-redis` |
| 노드 유형 | 연습: 가장 작은 노드 / 측정: t 계열이 아닌 노드(예: `cache.m7g.large`, E-6) |
| 복제본 | 0, 다중 AZ 끔 |
| 서브넷 그룹 / 영역 | `ticket-cache-subnets` / 2c |
| 보안 그룹 | `ticket-redis-sg` |
| 전송 중 암호화 | 끔(E-6) |
| 파라미터 그룹 | `ticket-valkey-noeviction` |
| 자동 백업 | 끔 |
| 유지 관리 기간 | 측정하지 않는 새벽 |

**E-4. 주소 저장**: 만들어진 캐시의 **기본 엔드포인트**(포트 제외)를 넣는다.

```powershell
aws ssm put-parameter --region ap-northeast-2 --name /ticket/prod/core/REDIS_HOST --type String --value <core 기본 엔드포인트> --overwrite
aws ssm put-parameter --region ap-northeast-2 --name /ticket/prod/queue/REDIS_HOST --type String --value <queue 기본 엔드포인트> --overwrite
```

## F. ECS 클러스터와 서버

**F-1. 클러스터와 측정용 서버 묶음**: ECS → 클러스터 → 클러스터 생성.

| 항목 | 값 |
| --- | --- |
| 이름 | `ticket` |
| 인프라 | **Amazon EC2 인스턴스**(Fargate 해제), Auto Scaling 그룹 새로 생성, 온디맨드 |
| AMI | Amazon Linux 2023(ECS 최적화) |
| 인스턴스 유형 | `c6i.large` |
| 인스턴스 역할 | `ticket-ecs-instance-role` |
| 원하는 용량 | 최소 0, 최대 3 |
| SSH 키 | 없음 |
| 네트워크 | 기본 VPC, 서브넷 `ticket-ecs-private-2c`만, 보안 그룹 `ticket-ecs-host-sg`, 퍼블릭 IP 끔 |
| 모니터링 | Container Insights 끔(유료) |

콘솔이 **Auto Scaling 그룹, 시작 템플릿, 용량 공급자**를 함께 만든다. 세 이름을 기록한다.

**F-2. 측정용 시작 템플릿 고치기**: EC2 → 시작 템플릿 → F-1이 만든 템플릿 → 템플릿 수정(새 버전).
1. 리소스 태그(인스턴스): `role` = `measure`
2. 고급 세부 정보
   - 메타데이터에서 태그 허용: 활성화(Datadog이 `role` 태그를 읽는다, E-12-6)
   - 메타데이터 응답 홉 제한: 2(컨테이너 안에서 메타데이터를 읽을 수 있게)
   - 사용자 데이터 끝에 한 줄 추가: `echo 'ECS_INSTANCE_ATTRIBUTES={"role":"measure"}' >> /etc/ecs/ecs.config`
3. 새 버전을 **기본 버전**으로 지정하고, Auto Scaling 그룹이 기본(또는 최신) 버전을 쓰는지 확인한다.

**F-3. 기타용 서버 묶음**
1. EC2 → 시작 템플릿 → F-2 템플릿을 원본으로 새 템플릿 `ticket-misc-lt`: 유형 `t3.small`, 태그 `role` = `misc`, 사용자 데이터의
   속성 값 `misc`.
2. EC2 → Auto Scaling 그룹 생성 `ticket-misc-asg`: 템플릿 `ticket-misc-lt`, 서브넷 `ticket-ecs-private-2c`, 원하는·최소 0, 최대 1,
   **인스턴스 축소 보호 켬**(용량 공급자의 종료 보호에 필요).
3. ECS → 클러스터 `ticket` → 인프라 → 용량 공급자 생성: `ticket-misc-cp`, 그룹 `ticket-misc-asg`, 관리형 조정 켬, 목표 용량 100%,
   관리형 종료 보호 켬.

## G. 💰 ALB

**G-1. 대상 그룹**: EC2 → 대상 그룹 → 생성, 대상 유형 **IP 주소**, 기본 VPC, HTTP. 대상 등록은 건너뛴다(ECS가 한다). 만든 뒤
속성에서 **등록 취소 지연 40초**(D1-2).

| 이름 | 포트 | 상태 확인 경로 |
| --- | --- | --- |
| `ticket-core-tg` | 8080 | `/actuator/health/readiness` |
| `ticket-queue-tg` | 8090 | `/actuator/health`(queue는 readiness 경로를 켜지 않았다) |
| `ticket-fe-tg` | 3000 | `/`(성공 코드 200-399) |

**G-2. ALB**: EC2 → 로드 밸런서 → Application Load Balancer 생성.
- 이름 `ticket-alb`, 인터넷 경계, IPv4, 기본 VPC
- 매핑: 2a·2c의 **공개 서브넷**
- 보안 그룹 `ticket-alb-sg`
- 리스너 HTTPS 443, 기본 작업 → `ticket-fe-tg`, 인증서는 ACM의 `oneticket.site`
- 유휴 시간 60초(기본값 그대로)

**G-3. 443 리스너 규칙**(위에서부터 우선순위)

| 조건 | 작업 |
| --- | --- |
| 호스트 헤더 `queue.oneticket.site`, `queue-state.oneticket.site` | `ticket-queue-tg`로 |
| 경로 `/health` | 고정 응답 200, `ok` |
| 경로 `/api/*`, `/ws`, `/ws/*` | `ticket-core-tg`로 |
| 그 밖(기본) | `ticket-fe-tg`로 |

**G-4. 80 리스너**: HTTPS 443으로 리디렉션(301).

## H. 태스크 정의와 서비스

**H-1. 태스크 정의**: ECS → 태스크 정의 → 새 태스크 정의(JSON으로 생성) → [부록 2](#부록-2-태스크-정의)를 붙여 넣는다. 다섯 개를
등록한다: `datadog-agent`, `ticket-queue-scheduler`, `ticket-queue-api`, `ticket-be`, `ticket-fe`.

**H-2. 서비스**: 클러스터 `ticket` → 서비스 → 생성. 위에서부터 차례로 만든다.

| 서비스 | 실행 방식 | 개수 | 네트워크 | 로드 밸런서 |
| --- | --- | --- | --- | --- |
| `datadog-agent` | 시작 유형 EC2, **서비스 유형 데몬** | 서버마다 1 | (bridge, 설정 없음) | 없음 |
| `ticket-queue-scheduler` | 용량 공급자 `ticket-misc-cp` | 1 | 비공개 서브넷 2c, `ticket-scheduler-task-sg` | 없음 |
| `ticket-queue-api` | 용량 공급자: F-1 측정용 | 1 | 비공개 2c, `ticket-queue-task-sg` | `ticket-queue-tg`, 기동 유예 120초 |
| `ticket-be` | 용량 공급자: F-1 측정용 | 1 | 비공개 2c, `ticket-core-task-sg` | `ticket-core-tg`, **기동 유예 180초**(E-11-5) |
| `ticket-fe` | 용량 공급자 `ticket-misc-cp` | 1 | 비공개 2c, `ticket-fe-task-sg` | `ticket-fe-tg`, 기동 유예 60초 |

모든 서비스에서 퍼블릭 IP는 끄고, 배포는 롤링 최소 100%·최대 200%, **배포 회로 차단기 + 롤백 켬**(E-11-5).

서비스를 만들면 용량 공급자가 서버를 자동으로 띄운다. EC2 화면에서 `role` 태그가 붙은 서버가 뜨고, ECS 클러스터의
"인프라" 탭에 등록되는지 본다.

## I. 주소 연결(Cloudflare)

FE 이미지는 API 주소 `https://oneticket.site`를 빌드 때 넣었고, 카카오 로그인도 이 주소로 돌아온다. 그래서 시험용 주소가 아니라
**주 주소를 ALB로 잠깐 옮겨서** 확인한다. 실사용자가 없고 옛 서버는 꺼 둔 상태다.

1. 지금 레코드 값을 기록한다: `oneticket.site`(A), `queue`(A), `queue-state`.
2. Cloudflare → `oneticket.site` → DNS에서 바꾼다.

| 이름 | 유형 | 대상 | 프록시 | TTL |
| --- | --- | --- | --- | --- |
| `oneticket.site` | CNAME | ALB DNS 이름 | 끔 | 1분 |
| `queue` | CNAME | ALB DNS 이름 | 끔 | 1분 |
| `queue-state` | CNAME | ALB DNS 이름 | **켬**(캐시 규칙 유지) | 자동 |

3. 1~2분 뒤 `nslookup oneticket.site`로 ALB 주소가 나오는지 본다.

## J. 확인과 정리

**J-1. 동작 확인**
- ALB 대상 그룹 세 개가 모두 healthy
- `https://oneticket.site` 열림, 카카오 로그인, 공연 → 좌석 선택 → 주문
- 대기열 join → state → enter, 좌석 화면 WebSocket 알림
- Datadog: `role:measure`·`role:misc` 호스트, `ticket-be`·`ticket-queue-api` APM 추적, 컨테이너 로그, `container.*` 지표

**J-2. 15초 멈춤 확인**(E-12-4): EC2 → 측정용 서버 → 연결 → Session Manager에서 무부하로 실행한다.

```bash
top -b -d 1 -n 60 | grep -E '^top|dockerd|containerd|java|agent'
```

15초 간격으로 `dockerd`·`containerd`가 튀지 않으면 통과다.

**J-3. 💰 정리**
1. ECS 서비스 다섯 개의 원하는 개수를 0으로(데몬 제외). 서버가 0대로 줄어드는지 본다.
2. ALB `ticket-alb` 삭제(대상 그룹은 남긴다)
3. NAT `ticket-nat` 삭제 → 탄력적 IP **릴리스**
4. ElastiCache 2개 삭제(최종 백업 없음)
5. Cloudflare 레코드를 1번에 기록한 값으로 되돌린다.
6. RDS 중지

**J-4. 남겨 두는 것(무료)**: 서브넷, 경로 표, S3 엔드포인트, 보안 그룹, IAM 역할, ECR, SSM, 클러스터, 시작 템플릿, Auto Scaling
그룹(0대), 용량 공급자, 대상 그룹, 태스크 정의, 서비스(0개). Terraform으로 가져올 때 그대로 쓴다.

## 다음: Terraform으로 가져오기

1. 상태 파일용 S3 버킷을 만든다(버전 관리 켬).
2. `ticket/ops/terraform`에 `import` 블록을 적는다. 기록해 둔 ID를 쓴다.
3. 켜 둔 상태(💰 포함)에서 `terraform plan -generate-config-out=generated.tf`로 코드를 만든다.
4. 정리: 기본값 지우기, 변수로 빼기, 💰 리소스에 `count = var.on ? 1 : 0`, RDS·기본 VPC·ACM은 읽기만, 서비스는 태스크 정의 변경 무시.
5. `terraform plan`에서 바꿀 것 0개 → `on=false`로 지우고 `on=true`로 다시 만들어 J-1을 반복한다.

## 부록 1. 실행 역할 인라인 정책

`ticket-core-exec` 예시. 다른 역할은 `Resource`의 경로만 D-2 표대로 바꾼다.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["ssm:GetParameters"],
      "Resource": [
        "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/shared/*",
        "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/*"
      ]
    }
  ]
}
```

SSM은 AWS 기본 키로 암호화하므로 KMS 권한은 따로 필요 없다.

## 부록 2. 태스크 정의

모든 Java 서비스는 같은 모양이다: Unix 소켓으로 Datadog에 보내고(E-12-2), 로그 파일 크기에 상한을 두고(E-12-3), 종료 대기
40초(D4-1)다. `<...>`는 실제 값으로 바꾼다. 비밀이 아닌 환경 변수의 값은 지금 서버의 env 파일에서 그대로 옮긴다.

### Datadog 에이전트(데몬)

Datadog 공식 예시(`datadog-agent-ecs-apm-uds.json`)에 로그 수집, `docker` 체크 끄기(빈 폴더 연결, E-12-4), EC2 태그 수집을 더했다.

```json
{
  "family": "datadog-agent",
  "networkMode": "bridge",
  "requiresCompatibilities": ["EC2"],
  "executionRoleArn": "arn:aws:iam::<계정ID>:role/ticket-dd-exec",
  "containerDefinitions": [
    {
      "name": "datadog-agent",
      "image": "public.ecr.aws/datadog/agent:7",
      "cpu": 100,
      "memory": 512,
      "essential": true,
      "environment": [
        { "name": "DD_SITE", "value": "us5.datadoghq.com" },
        { "name": "DD_ENV", "value": "prod" },
        { "name": "DD_APM_ENABLED", "value": "true" },
        { "name": "DD_APM_RECEIVER_SOCKET", "value": "/var/run/datadog/apm.socket" },
        { "name": "DD_DOGSTATSD_SOCKET", "value": "/var/run/datadog/dsd.socket" },
        { "name": "DD_LOGS_ENABLED", "value": "true" },
        { "name": "DD_LOGS_CONFIG_CONTAINER_COLLECT_ALL", "value": "true" },
        { "name": "DD_LOGS_CONFIG_DOCKER_CONTAINER_USE_FILE", "value": "true" },
        { "name": "DD_CONTAINER_EXCLUDE_LOGS", "value": "name:datadog-agent" },
        { "name": "DD_PROCESS_AGENT_ENABLED", "value": "false" },
        { "name": "DD_COLLECT_EC2_TAGS", "value": "true" },
        { "name": "DD_COLLECT_EC2_TAGS_USE_IMDS", "value": "true" }
      ],
      "secrets": [
        { "name": "DD_API_KEY", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/datadog/DD_API_KEY" }
      ],
      "mountPoints": [
        { "sourceVolume": "docker_sock", "containerPath": "/var/run/docker.sock", "readOnly": true },
        { "sourceVolume": "proc", "containerPath": "/host/proc", "readOnly": true },
        { "sourceVolume": "cgroup", "containerPath": "/host/sys/fs/cgroup", "readOnly": true },
        { "sourceVolume": "dd-sockets", "containerPath": "/var/run/datadog", "readOnly": false },
        { "sourceVolume": "docker_logs", "containerPath": "/var/lib/docker/containers", "readOnly": true },
        { "sourceVolume": "dd-run", "containerPath": "/opt/datadog-agent/run", "readOnly": false },
        { "sourceVolume": "empty-docker-check", "containerPath": "/etc/datadog-agent/conf.d/docker.d", "readOnly": true }
      ]
    }
  ],
  "volumes": [
    { "name": "docker_sock", "host": { "sourcePath": "/var/run/docker.sock" } },
    { "name": "proc", "host": { "sourcePath": "/proc/" } },
    { "name": "cgroup", "host": { "sourcePath": "/sys/fs/cgroup/" } },
    { "name": "dd-sockets", "host": { "sourcePath": "/var/run/datadog" } },
    { "name": "docker_logs", "host": { "sourcePath": "/var/lib/docker/containers" } },
    { "name": "dd-run", "host": { "sourcePath": "/opt/datadog-agent/run" } },
    { "name": "empty-docker-check", "host": { "sourcePath": "/opt/datadog-agent/empty-docker.d" } }
  ]
}
```

확인할 것: 서버에 없는 폴더(`/opt/datadog-agent/empty-docker.d`)를 Docker가 빈 폴더로 만들어 연결하는지, `docker` 체크가 실제로
꺼졌는지(서버에서 `docker exec <에이전트> agent status`의 체크 목록에 `docker`가 없는지).

### Core(`ticket-be`)

CPU 1792·메모리 2560은 c6i.large(2048 단위) 한 대에 Core가 하나만 들어가게 잡은 값이다(에이전트 100 + Core 1792 = 1892,
남은 156으로는 Core가 하나 더 못 뜬다).

```json
{
  "family": "ticket-be",
  "networkMode": "awsvpc",
  "requiresCompatibilities": ["EC2"],
  "cpu": "1792",
  "memory": "2560",
  "executionRoleArn": "arn:aws:iam::<계정ID>:role/ticket-core-exec",
  "containerDefinitions": [
    {
      "name": "ticket-be",
      "image": "<계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com/ticket-be:<커밋>",
      "essential": true,
      "portMappings": [{ "containerPort": 8080, "protocol": "tcp" }],
      "stopTimeout": 40,
      "environment": [
        { "name": "SPRING_DATA_REDIS_PORT", "value": "6379" },
        { "name": "JAVA_TOOL_OPTIONS", "value": "-javaagent:/opt/datadog/dd-java-agent.jar" },
        { "name": "DD_SERVICE", "value": "ticket-be" },
        { "name": "DD_ENV", "value": "prod" },
        { "name": "DD_VERSION", "value": "<커밋>" },
        { "name": "DD_TRACE_AGENT_URL", "value": "unix:///var/run/datadog/apm.socket" },
        { "name": "DD_DOGSTATSD_URL", "value": "unix:///var/run/datadog/dsd.socket" },
        { "name": "DD_LOGS_INJECTION", "value": "true" },
        { "name": "DD_PROFILING_ENABLED", "value": "false" },
        { "name": "<core-api.env.txt의 비밀이 아닌 키>", "value": "<값>" }
      ],
      "secrets": [
        { "name": "SPRING_DATA_REDIS_HOST", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/REDIS_HOST" },
        { "name": "JWT_SECRET", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/shared/JWT_SECRET" },
        { "name": "ADMISSION_TOKEN_SECRET_KEY", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/shared/ADMISSION_TOKEN_SECRET_KEY" },
        { "name": "SPRING_DATASOURCE_PASSWORD", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/SPRING_DATASOURCE_PASSWORD" },
        { "name": "KAKAO_CLIENT_SECRET", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/KAKAO_CLIENT_SECRET" },
        { "name": "KAKAO_ADMIN_KEY", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/KAKAO_ADMIN_KEY" },
        { "name": "GOOGLE_CLIENT_SECRET", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/GOOGLE_CLIENT_SECRET" },
        { "name": "OAUTH2_REQUEST_COOKIE_KEY", "valueFrom": "arn:aws:ssm:ap-northeast-2:<계정ID>:parameter/ticket/prod/core/OAUTH2_REQUEST_COOKIE_KEY" }
      ],
      "mountPoints": [{ "sourceVolume": "dd-sockets", "containerPath": "/var/run/datadog", "readOnly": true }],
      "dockerLabels": {
        "com.datadoghq.tags.service": "ticket-be",
        "com.datadoghq.tags.env": "prod",
        "com.datadoghq.tags.version": "<커밋>",
        "com.datadoghq.ad.logs": "[{\"source\":\"java\",\"service\":\"ticket-be\"}]",
        "com.datadoghq.ad.checks": "{\"openmetrics\":{\"init_config\":{},\"instances\":[{\"openmetrics_endpoint\":\"http://%%host%%:8080/actuator/prometheus\",\"namespace\":\"ticket\",\"metrics\":[\".*\"]}]}}"
      },
      "logConfiguration": { "logDriver": "json-file", "options": { "max-size": "10m", "max-file": "3" } }
    }
  ],
  "volumes": [{ "name": "dd-sockets", "host": { "sourcePath": "/var/run/datadog" } }]
}
```

`core-api.env.txt`에서 옮길 비밀이 아닌 키(값이 있으면): `SPRING_PROFILES_ACTIVE`, `SPRING_DATASOURCE_URL`,
`SPRING_DATASOURCE_USERNAME`, `ADMISSION_TOKEN_*`(비밀 키 제외), `APP_AUTH_*`, `APP_CORS_ALLOWED_ORIGINS`, `GOOGLE_CLIENT_ID`,
`KAKAO_CLIENT_ID`, `JWT_*_EXPIRATION_SECONDS`, `OAUTH2_*_REDIRECT_URI`, `WORKER_ENABLED`. 옛 Oracle wallet 볼륨은 옮기지 않는다.

### queue-api(`ticket-queue-api`)

Core와 같은 모양에서 아래만 다르다.
- `family`·컨테이너 이름 `ticket-queue-api`, 이미지 `.../ticket-queue-api:<커밋>`, 포트 8090, 실행 역할 `ticket-queue-exec`
- `environment`
  - `DD_SERVICE=ticket-queue-api`, `DD_RUNTIME_METRICS_ENABLED=true`
  - 지금 `.env`의 `JWT_ISSUER`, `QUEUE_*` 일곱 개(`DEFAULT_QUEUE_TTL`, `ADVANCE_BATCH_SIZE`, `DEFAULT_REFRESH_AFTER_MS`,
    `SHARD_COUNT`, `SLOT_SIZE_MILLIS`, `SLOT_CLOSE_GRACE_MILLIS`, `ADVANCE_INTERVAL_MS`)
  - `DD_PROFILING_ENABLED`는 빼도 된다.
- `secrets`: `SPRING_DATA_REDIS_HOST`(queue 주소), `JWT_SECRET`, `ADMISSION_TOKEN_SECRET_KEY`(shared), `QUEUE_TOKEN_SECRET`(queue)
- `dockerLabels`: 서비스 이름만 바꾸고 `openmetrics` 체크는 뺀다(지금 queue도 쓰지 않는다).

### queue-scheduler(`ticket-queue-scheduler`)

- `cpu` 256, `memory` 512, 포트 없음, 실행 역할 `ticket-scheduler-exec`
- `environment`: `DD_SERVICE=ticket-queue-scheduler`, `QUEUE_*` 일곱 개(queue-api와 **같은 값**), 소켓·`JAVA_TOOL_OPTIONS`는 Core와 같음
- `secrets`: `SPRING_DATA_REDIS_HOST` 하나(queue 주소). API 비밀값은 넣지 않는다.

### FE(`ticket-fe`)

```json
{
  "family": "ticket-fe",
  "networkMode": "awsvpc",
  "requiresCompatibilities": ["EC2"],
  "cpu": "512",
  "memory": "768",
  "containerDefinitions": [
    {
      "name": "ticket-fe",
      "image": "docker.io/<Docker Hub 계정>/ticket-fe:latest",
      "essential": true,
      "portMappings": [{ "containerPort": 3000, "protocol": "tcp" }],
      "command": ["node_modules/.bin/next", "start", "--keepAliveTimeout", "75000"],
      "stopTimeout": 30,
      "dockerLabels": {
        "com.datadoghq.ad.logs": "[{\"source\":\"nodejs\",\"service\":\"ticket-fe\"}]"
      },
      "logConfiguration": { "logDriver": "json-file", "options": { "max-size": "10m", "max-file": "3" } }
    }
  ]
}
```

`command`는 FE 이미지의 시작 명령(`pnpm start` = `next start`)을 바꿔 연결 유지 시간을 ALB보다 길게 둔다(E-9). FE 저장소는
고치지 않는다. 기타용 서버(t3.small)에는 에이전트 100/512 + scheduler 256/512 + FE 512/768이 들어간다.
