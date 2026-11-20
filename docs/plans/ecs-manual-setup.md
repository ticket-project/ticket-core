# ECS 손 구성 순서

상태: 완료(2026-11-16). 지금 원본은 [`ops/terraform`](../../ops/terraform/README.md)이다.

작성 2026-11-16. ECS 전환(scale-out-decisions [E 절](scale-out-decisions.md#e-ecs-전환2026-11-13))을 **한 번은 AWS 콘솔에서 손으로**
만들어 실제로 동작시키고, 그 설정을 Terraform으로 가져오기 위한 순서다. 무엇을 왜 골랐는지(결정)는 E 절이 원본이고, 이 문서는
단계마다 **무엇을 만드나 → 왜 필요한가 → 어떻게(클릭 순서) → 확인 → 기록**을 적는다.

## 0. 먼저 읽기

### 전체 흐름

1. **손으로 만들기**: A~I. 처음이면 하루쯤 걸린다.
2. **동작 확인**: J-1·J-2.
3. **정리**: J-3. 요금이 나가는 것(💰)만 지우고 무료인 것은 남긴다.
4. **Terraform으로 가져오기**: 마지막 절. 손으로 만들어 동작을 확인한 설정을 Terraform이 읽어 코드로 만든다
   (`import` 블록 + `terraform plan -generate-config-out`). 처음부터 새로 쓰면 콘솔에서 맞춰 둔 값을 빠뜨리기 쉽기 때문이다.
5. 코드를 정리하고 `on=false` → `on=true`로 Terraform이 새로 만든 것으로도 동작하는지 확인한다.

### 완성되면 이런 모양이다

```
사용자 ──HTTPS──▶ Cloudflare DNS ──▶ ALB(공개 서브넷, ACM 인증서)
                                      ├─ /api/*, /ws/*        ─▶ Core 태스크        ┐
                                      ├─ queue 주소           ─▶ queue-api 태스크   ├ 비공개 서브넷 2c
                                      └─ 나머지               ─▶ FE 태스크          ┘ (서버: 측정용 c6i.large, 기타용 t3.small)
비공개 서브넷의 서버·태스크 ──밖으로 나갈 때──▶ NAT Gateway(공개 서브넷) ──▶ 인터넷(카카오, Datadog, Docker Hub)
                        ──ECR 이미지 데이터──▶ S3 엔드포인트(NAT를 거치지 않음)
Core·queue ──▶ ElastiCache(Redis 2개)   Core ──▶ RDS(그대로)
```

### 시작 전에 확인된 것(2026-11-16)

- RDS, 지금 EC2, 부하 발생기가 모두 **기본 VPC**(`172.31.0.0/16`)에 있다. RDS는 2c 영역이고 공개 접근이 꺼져 있다. 그래서 ECS도
  같은 VPC에 서브넷만 새로 만든다.
- 계정 vCPU 한도 32. 측정 최대 구성(서버 4~5대 + 부하 발생기)을 띄워도 남는다.
- AWS CLI는 IAM 사용자로 로그인, Terraform 1.17.1 설치, Cloudflare 토큰은 PC 환경 변수 `CLOUDFLARE_API_TOKEN`.

### 지킬 것

- **ID 기록**: 이 저장소는 공개라 계정 ID·리소스 ID를 문서에 적지 않는다. 만들 때마다 ID를 git 밖(작업 폴더 ticket-workspace의
  local-env 폴더, 파일 ecs-manual-ids.md)에 적는다. Terraform으로 가져올 때 이 ID가 필요하다. 아래의 `<계정ID>` 같은 자리는 그 값으로
  바꿔 쓴다.
- **💰 = 켜 둔 동안 요금**: NAT Gateway, 탄력적 IP, ElastiCache, ALB, EC2 서버. 전부 켜 두면 시간당 약 0.3~0.5달러(추정)다.
  그날 작업을 끝낼 때 J-3으로 지운다.
- **리전**은 서울(`ap-northeast-2`). 콘솔 오른쪽 위에서 매번 확인한다.
- 이름은 `ticket-`으로 시작한다. 나중에 Terraform으로 가져올 때 찾기 쉽다.

---

## A. 네트워크(약 40분)

ECS 서버와 태스크가 놓일 자리와, 그곳에서 인터넷으로 나가는 길, 누가 누구에게 접속할 수 있는지를 만든다.

### A-1. 비공개 서브넷 2개

- **무엇**: 기본 VPC 안에 새 서브넷 두 개(`ticket-ecs-private-2c`, `ticket-ecs-private-2a`).
- **왜**
  - ECS 서버·태스크·Redis를 **인터넷에서 직접 닿지 않는 곳**에 두려고 만든다. 밖에서 들어오는 요청은 ALB만 받는다(E-5).
  - 지금 기본 VPC의 서브넷은 공개 서브넷 4개(EC2용)와 RDS 전용 작은 서브넷 4개뿐이라, 겹치지 않는 새 주소 범위를 쓴다.
  - `/20`(주소 4,096개)로 넉넉히 잡는다. `awsvpc` 방식에서는 **태스크마다 사설 IP를 하나씩** 쓰기 때문이다.
  - 측정용 서버는 2c에만 띄운다. RDS와 지금 Core가 2c라 11월 측정과 조건이 같다. 2a는 나중의 이중화와 ElastiCache 서브넷
    그룹을 위해 함께 만든다.
- **어떻게**: VPC 콘솔 → 왼쪽 **서브넷** → **서브넷 생성**
  1. VPC ID: 기본 VPC(`172.31.0.0/16`)
  2. 서브넷 1: 이름 `ticket-ecs-private-2c`, 가용 영역 `ap-northeast-2c`, IPv4 서브넷 CIDR `172.31.80.0/20`
  3. **새 서브넷 추가** → 서브넷 2: 이름 `ticket-ecs-private-2a`, 가용 영역 `ap-northeast-2a`, CIDR `172.31.96.0/20`
  4. **서브넷 생성**
- **확인**: 서브넷 목록에서 두 서브넷의 "퍼블릭 IPv4 주소 자동 할당"이 "아니요"인지 본다(기본값).
- **기록**: 두 서브넷 ID.

### A-2. 💰 NAT Gateway

- **무엇**: 비공개 서브넷에서 인터넷으로 **나가기만** 하는 출구(`ticket-nat`).
- **왜**
  - 비공개 서브넷의 서버·태스크는 공인 IP가 없어 그대로는 인터넷에 못 나간다. 그런데 나가야 할 곳이 있다.
    - 카카오 로그인 서버 호출
    - Datadog으로 지표 전송
    - Docker Hub의 FE 이미지 받기
    - 서버가 ECS·SSM 서비스와 통신하기
  - NAT는 안에서 밖으로 나가는 연결만 허용하고, 밖에서 안으로 먼저 들어오는 연결은 막는다.
  - NAT 자신은 인터넷에 닿아야 하므로 **공개 서브넷**에 둔다.
  - 시간당 요금이 나가므로 측정할 때만 둔다(E-3).
- **어떻게**: VPC 콘솔 → **NAT 게이트웨이** → **NAT 게이트웨이 생성**
  1. 이름 `ticket-nat`
  2. 서브넷: 기본 VPC의 **2c 공개 서브넷**(`172.31.32.0/20`)
  3. 연결 유형: **퍼블릭**
  4. **탄력적 IP 할당** 클릭(NAT가 쓸 고정 공인 IP)
  5. **NAT 게이트웨이 생성** → 상태가 `Available`이 될 때까지 1~2분 기다린다.
- **기록**: NAT 게이트웨이 ID, 탄력적 IP 할당 ID.

### A-3. 경로 표(라우팅 테이블)

- **무엇**: "인터넷으로 가는 패킷은 NAT로 보내라"는 규칙을 담은 경로 표(`ticket-ecs-private-rt`).
- **왜**
  - 새로 만든 서브넷은 기본 VPC의 기본 경로 표를 따른다. 그 표는 "인터넷 = 인터넷 게이트웨이"인데, 인터넷 게이트웨이는 공인
    IP가 있는 대상만 내보내 준다.
  - 그래서 비공개 서브넷 전용 표를 만들어 인터넷 방향을 NAT로 바꾼다.
- **어떻게**: VPC 콘솔 → **라우팅 테이블** → **라우팅 테이블 생성**
  1. 이름 `ticket-ecs-private-rt`, VPC: 기본 VPC → 생성
  2. 만든 표 선택 → **라우팅** 탭 → **라우팅 편집** → **라우팅 추가**: 대상 `0.0.0.0/0`, 대상 유형 **NAT 게이트웨이** →
     `ticket-nat` → 저장
  3. **서브넷 연결** 탭 → **서브넷 연결 편집** → A-1의 두 서브넷 체크 → 저장
- **확인**: 라우팅 탭에 `172.31.0.0/16 → local`과 `0.0.0.0/0 → nat-...` 두 줄이 있다.
- **기록**: 라우팅 테이블 ID.

### A-4. S3 게이트웨이 엔드포인트(무료)

- **무엇**: VPC 안에서 S3로 가는 전용 통로.
- **왜**
  - ECR 이미지는 실제 데이터가 S3에 저장된다. 이 통로가 없으면 이미지를 받을 때마다 NAT를 거쳐 **NAT 데이터 처리 요금**이 붙는다.
  - 게이트웨이 엔드포인트는 무료다(E-11-1). 서버가 많아질수록 차이가 커진다.
- **어떻게**: VPC 콘솔 → **엔드포인트** → **엔드포인트 생성**
  1. 이름 `ticket-s3-endpoint`, 서비스 범주 **AWS 서비스**
  2. 서비스 검색에 `s3` → `com.amazonaws.ap-northeast-2.s3` 중 **유형이 Gateway**인 것 선택
  3. VPC: 기본 VPC, 라우팅 테이블: `ticket-ecs-private-rt` 체크
  4. 정책: 전체 액세스 → **엔드포인트 생성**
- **확인**: `ticket-ecs-private-rt`의 라우팅에 `pl-...(S3) → vpce-...` 줄이 생긴다.
- **기록**: 엔드포인트 ID.

### A-5. 보안 그룹 7개

- **무엇**: 대상마다 붙이는 방화벽. 들어오는 규칙만 정하고, 나가는 규칙은 기본값(전부 허용)을 둔다.
- **왜**
  - `awsvpc` 방식에서는 **태스크마다 자기 보안 그룹**이 붙는다. 그래서 "Core 태스크는 ALB에서 오는 8080만 받는다"처럼 서비스
    단위로 막을 수 있다(E-5).
  - 규칙의 출처를 IP가 아니라 **다른 보안 그룹**으로 적는다. 태스크 IP는 뜰 때마다 바뀌지만, "이 보안 그룹이 붙은 것"이라는
    조건은 바뀌지 않는다.
- **어떻게**: EC2 콘솔 → **보안 그룹** → **보안 그룹 생성**(VPC: 기본 VPC)을 아래 순서대로 7번 한다. 출처로 다른 보안 그룹을 고르려면
  그 그룹이 먼저 있어야 하므로 위에서부터 만든다.

| 순서 | 이름 | 들어오는 규칙(유형/포트 ← 소스) | 왜 |
| --- | --- | --- | --- |
| 1 | `ticket-alb-sg` | HTTP 80 ← `0.0.0.0/0`, HTTPS 443 ← `0.0.0.0/0` | 사용자는 ALB로만 들어온다 |
| 2 | `ticket-ecs-host-sg` | 없음 | 서버로 직접 들어올 일이 없다. 접속은 Session Manager로 한다(D-1) |
| 3 | `ticket-core-task-sg` | 사용자 지정 TCP 8080 ← `ticket-alb-sg` / 8080 ← `ticket-ecs-host-sg` / 8080 ← 부하 발생기 보안 그룹 | ALB의 요청, 서버의 Datadog 에이전트가 `/actuator/prometheus`를 읽기, 측정 도구가 Core 지표 읽기(D4-2) |
| 4 | `ticket-queue-task-sg` | 8090 ← `ticket-alb-sg` / 8090 ← `ticket-ecs-host-sg` | ALB의 요청, Datadog 에이전트 |
| 5 | `ticket-scheduler-task-sg` | 없음 | 외부 요청을 받지 않는다 |
| 6 | `ticket-fe-task-sg` | 3000 ← `ticket-alb-sg` | ALB의 요청 |
| 7 | `ticket-redis-sg` | 6379 ← `ticket-core-task-sg`, `ticket-queue-task-sg`, `ticket-scheduler-task-sg` | Redis는 비밀번호 대신 이 규칙으로만 막는다(E-6) |

- 소스에 보안 그룹을 넣는 법: 규칙 추가 → 소스 칸에 `sg-` 또는 이름을 입력하면 목록에서 고를 수 있다.
- 부하 발생기 보안 그룹은 EC2 → 인스턴스 → `ticket-load-test` → 보안 탭에서 찾는다.
- **기록**: 7개 보안 그룹 ID.

### A-6. RDS 보안 그룹에 규칙 하나 추가

- **무엇**: 지금 RDS 보안 그룹에 "Core 태스크에서 오는 5432 허용"을 더한다.
- **왜**: 지금 규칙은 옛 Core EC2만 허용한다. 새 Core 태스크는 다른 보안 그룹을 달고 오므로 그대로는 DB에 못 붙는다. **기존 규칙은
  지우지 않는다.** 옛 서버도 계속 쓸 수 있어야 한다.
- **어떻게**: RDS 콘솔 → 데이터베이스 `ticket-core-db` → **연결 및 보안** 탭 → VPC 보안 그룹 링크 클릭 → **인바운드 규칙 편집** →
  **규칙 추가**: PostgreSQL(5432), 소스 `ticket-core-task-sg` → 저장.
- **기록**: RDS 보안 그룹 ID, 추가한 규칙 ID.

---

## B. 이미지 저장소(약 20분)

### B-1. ECR 저장소 3개

- **무엇**: Core·queue-api·scheduler 이미지를 보관할 AWS 저장소.
- **왜**: Docker Hub 대신 ECR에서 받으면 다음과 같다(E-11-1).
  - 서버가 IAM 권한만으로 받는다(비밀번호 불필요).
  - 같은 리전이라 빠르다.
  - 서버가 많아져도 Docker Hub 받기 횟수 제한에 걸리지 않는다.
  - FE는 Docker Hub 공개 저장소를 그대로 쓴다(E-11-2).
- **어떻게**: ECR 콘솔 → **프라이빗 레지스트리 → 리포지토리** → **리포지토리 생성**
  1. 이름 `ticket-be` → 생성. 같은 방법으로 `ticket-queue-api`, `ticket-queue-scheduler`
  2. 각 저장소 → **수명 주기 정책** → 규칙 생성: "이미지 수가 10 초과이면 만료". 이유: 저장 요금이 꺼 둔 동안에도 나가서 오래된
     이미지를 자동으로 지운다.
- **기록**: 저장소 URI 3개.

### B-2. 지금 운영 이미지를 ECR로 옮기기

- **무엇**: Docker Hub에 있는 지금 운영 이미지를 받아 ECR에 다시 올린다.
- **왜**: 새 배포 workflow(Terraform 다음 단계)가 생기기 전까지 ECS가 띄울 이미지가 ECR에 있어야 한다.
- **어떻게**: Docker Hub 각 저장소의 **Tags**에서 가장 최근 태그(커밋 해시)를 확인한 뒤 PowerShell에서 실행한다(Rancher Desktop
  실행 중이어야 한다).

```powershell
aws ecr get-login-password --region ap-northeast-2 | docker login --username AWS --password-stdin <계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com
docker pull <Docker Hub 계정>/ticket-be:<커밋>
docker tag <Docker Hub 계정>/ticket-be:<커밋> <계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com/ticket-be:<커밋>
docker push <계정ID>.dkr.ecr.ap-northeast-2.amazonaws.com/ticket-be:<커밋>
```

  `ticket-queue-api`, `ticket-queue-scheduler`도 같은 방식이다.
- **확인**: ECR 각 저장소에 이미지 태그가 보인다.
- **참고**: 지금 이미지에는 Tomcat 연결 유지 75초(E-9)와 queue `no-store` 헤더가 아직 없다. 리허설 중 가끔 502가 보이면 이 때문일
  수 있다.

---

## C. 비밀값(약 15분)

- **무엇**: 비밀번호·키 9개를 SSM Parameter Store에 `SecureString`(AWS 기본 키로 암호화)으로 넣는다.
- **왜**
  - ECS는 태스크를 띄울 때 SSM에서 값을 읽어 환경 변수로 넣는다(E-7).
  - 서버에 env 파일을 두거나 태스크 정의에 값을 직접 적지 않아도 된다.
  - Core와 queue가 반드시 같아야 하는 값(`JWT_SECRET`, `ADMISSION_TOKEN_SECRET_KEY`)을 한곳에서 관리한다.
- **어떻게**
  1. **값 확인**: 지금 값은 Core 서버의 `core-api.env.txt`, queue 서버의 `/home/ubuntu/ticket-queue/.env`에 있다. 옛 서버를 잠깐
     켜서 본다.
  2. **넣기**: 아래를 PowerShell에 붙여 넣으면 이름마다 값을 묻는다. 입력한 값은 화면과 PowerShell 기록 파일에 남지 않는다.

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

- **확인**: 값 없이 이름만 본다.
  ```powershell
  aws ssm get-parameters-by-path --region ap-northeast-2 --path /ticket/prod --recursive --query "Parameters[].Name"
  ```
- **참고**: Redis 주소는 E-4에서 넣는다.

---

## D. 권한(약 20분)

### D-1. 서버 역할 `ticket-ecs-instance-role`

- **무엇**: ECS 서버(EC2)에 붙이는 권한.
- **왜**: 서버 안의 ECS 에이전트가 할 일이 있다.
  - 클러스터에 "나 왔어"라고 등록하기
  - 태스크 상태 보고하기
  - **Session Manager**로 접속 받기. SSH 키·공인 IP 없이 콘솔에서 서버 셸을 여는 기능이고, 15초 멈춤 확인(J-2)에 쓴다.
- **어떻게**: IAM 콘솔 → **역할** → **역할 생성**
  1. 신뢰할 엔터티: **AWS 서비스**, 사용 사례 **EC2** → 다음
  2. 권한 정책 검색해서 두 개 체크: `AmazonEC2ContainerServiceforEC2Role`, `AmazonSSMManagedInstanceCore` → 다음
  3. 이름 `ticket-ecs-instance-role` → 생성
- **기록**: 역할 ARN.

### D-2. 실행 역할 4개

- **무엇**: ECS가 **태스크를 띄울 때** 쓰는 권한(이미지 받기, SSM 비밀값 읽기).
- **왜**
  - 서비스마다 역할을 나눠 **자기 비밀값만** 읽게 한다(E-7).
  - 특히 queue-scheduler는 API 비밀값을 받으면 안 된다(ticket-queue 규칙). 권한 차원에서도 막아 두면, 실수로 태스크 정의에
    적어도 태스크가 뜨지 않는다.
- **어떻게**: IAM 콘솔 → **역할 생성**
  1. 신뢰할 엔터티: **AWS 서비스**, 서비스 **Elastic Container Service**, 사용 사례 **Elastic Container Service Task** → 다음
  2. 권한 정책 `AmazonECSTaskExecutionRolePolicy` 체크 → 이름 입력 → 생성
  3. 만든 역할 → **권한 추가 → 인라인 정책 생성** → JSON 탭 → [부록 1](#부록-1-실행-역할-인라인-정책)을 붙여 넣고 경로를 아래 표대로
     바꾼다 → 이름 `ssm-read` → 생성

| 역할 | 읽을 수 있는 SSM(`Resource`) |
| --- | --- |
| `ticket-core-exec` | `/ticket/prod/shared/*`, `/ticket/prod/core/*` |
| `ticket-queue-exec` | `/ticket/prod/shared/*`, `/ticket/prod/queue/*` |
| `ticket-scheduler-exec` | `/ticket/prod/queue/REDIS_HOST` 하나만 |
| `ticket-dd-exec` | `/ticket/prod/datadog/*` |

  FE는 공개 이미지를 받고 비밀값이 없어 실행 역할이 필요 없다.
- **기록**: 역할 ARN 4개.

---

## E. 💰 Redis(약 30분, 만드는 데 10분쯤 기다림)

### E-1. 캐시 서브넷 그룹 `ticket-cache-subnets`

- **무엇**: "Redis를 이 서브넷들 중에 놓아라"라는 목록.
- **왜**: ElastiCache는 서브넷을 직접 고르지 않고 이 그룹에서 고른다. Redis도 비공개 서브넷에 둔다.
- **어떻게**: ElastiCache 콘솔 → **서브넷 그룹** → **서브넷 그룹 생성** → 이름 `ticket-cache-subnets`, VPC 기본 VPC, 서브넷 A-1 두
  개 → 생성.

### E-2. 파라미터 그룹 `ticket-valkey-noeviction`

- **무엇**: Redis 설정 묶음. `maxmemory-policy`를 `noeviction`으로 바꾼다.
- **왜**: 기본값은 메모리가 차면 **오래된 키를 조용히 지우는** 정책이다. Core Redis에는 좌석 선점이 들어 있어서, 조용히 지워지면
  같은 좌석이 다시 팔릴 수 있다. `noeviction`은 지우는 대신 새 쓰기를 거절해 문제를 드러낸다(D1-4에서 유지하기로 함).
- **어떻게**: ElastiCache 콘솔 → **파라미터 그룹** → **생성** → 이름 `ticket-valkey-noeviction`, 패밀리는 만들 캐시와 같은 Valkey
  버전 → 생성 → 그룹 선택 → **파라미터 편집** → `maxmemory-policy` 검색 → `noeviction` → 저장.

### E-3. 캐시 2개 `ticket-core-redis`, `ticket-queue-redis`

- **무엇**: Core용, queue용 Redis(Valkey).
- **왜 따로**: queue는 Core의 Redis를 건드리지 않는다는 규칙이 있고, 둘의 부하가 섞이면 측정이 흐려진다(E-6).
- **어떻게**: ElastiCache 콘솔 → **Valkey 캐시** → **Valkey 캐시 생성**
  1. 배포 옵션: **자체 캐시 설계**(Serverless 아님), 생성 방법: **클러스터 캐시** → 표준 생성
  2. 클러스터 모드: **비활성화**. queue도 지금은 끄고 필요할 때 켠다(E-6).
  3. 위치: AWS 클라우드, **다중 AZ 끔**, 자동 장애 조치 끔(복제본을 두지 않으므로)
  4. 이름 `ticket-core-redis`, 엔진 버전 최신, 포트 6379, 파라미터 그룹 `ticket-valkey-noeviction`
  5. 노드 유형: 연습이면 가장 작은 것으로 아낀다. **측정할 때는 t 계열이 아닌 것**(예: `cache.m7g.large`)을 쓴다. t 계열은
     크레딧이 떨어지면 느려져 숫자가 흔들린다.
  6. 복제본 수: **0**
  7. 서브넷 그룹 `ticket-cache-subnets`, 가용 영역 배치: 2c 지정
  8. 보안 그룹 `ticket-redis-sg`. 기본 보안 그룹이 선택돼 있으면 뺀다.
  9. 전송 중 암호화: **끔**. 비밀번호를 걸려면 이걸 켜야 하는데, 요청마다 Core CPU를 더 쓴다. 보안 그룹으로 막는다(E-6).
  10. 자동 백업: 끔. 유지 관리 기간: 측정하지 않는 새벽 시간.
  11. 생성 → 상태가 `Available`이 될 때까지 기다린다(10분 안팎).
  12. 같은 방법으로 `ticket-queue-redis`
- **기록**: 두 캐시 이름과 **기본 엔드포인트**.

### E-4. Redis 주소를 SSM에 넣기

- **왜**: 태스크 정의에는 주소를 직접 적지 않고 SSM 이름만 적는다. ElastiCache는 지우고 다시 만들 때 주소가 바뀔 수 있어서다.
  다음에 켤 때는 Terraform이 새 주소를 여기에 쓴다(E-11-4).
- **어떻게**(기본 엔드포인트에서 `:6379` 같은 포트는 뺀다):

```powershell
aws ssm put-parameter --region ap-northeast-2 --name /ticket/prod/core/REDIS_HOST --type String --value <core 기본 엔드포인트> --overwrite
aws ssm put-parameter --region ap-northeast-2 --name /ticket/prod/queue/REDIS_HOST --type String --value <queue 기본 엔드포인트> --overwrite
```

---

## F. ECS 클러스터와 서버(약 40분)

### F-1. 클러스터와 측정용 서버 묶음

- **무엇**: ECS 클러스터 `ticket`과, Core·queue-api가 올라갈 c6i.large 서버 묶음.
- **왜**
  - 클러스터는 "서버 여러 대를 묶은 무리"이고, ECS가 어느 서버에 무엇을 띄울지 정한다.
  - 이 화면에서 EC2 방식을 고르면 콘솔이 세 가지를 함께 만들어 준다.
    - **Auto Scaling 그룹**: 서버 N대 유지
    - **시작 템플릿**: 서버 설계도
    - **용량 공급자**: 태스크 자리가 모자라면 서버를 늘림
  - 콘솔이 무엇을 만드는지가 이 단계의 학습 포인트다.
- **어떻게**: ECS 콘솔 → **클러스터** → **클러스터 생성**

| 항목 | 값 | 왜 |
| --- | --- | --- |
| 클러스터 이름 | `ticket` | |
| 인프라 | **Amazon EC2 인스턴스**만(Fargate 체크 해제) | 전부 ECS on EC2(E-2) |
| Auto Scaling 그룹 | 새 ASG 생성, 온디맨드 | 오픈 중 회수되는 Spot은 쓰지 않는다(E-0) |
| 운영 체제 | Amazon Linux 2023 | ECS 에이전트·Docker가 미리 깔린 ECS 최적화 이미지 |
| EC2 인스턴스 유형 | `c6i.large` | 11월 측정과 같은 사양(E-2) |
| EC2 인스턴스 역할 | `ticket-ecs-instance-role` | D-1 |
| 원하는 용량 | 최소 0, 최대 3 | 평소 0대, 측정 때 Core 최대 3대 |
| SSH 키 페어 | 없음 | 접속은 Session Manager |
| 루트 EBS 볼륨 | 기본값(30GiB) | |
| 네트워크: VPC | 기본 VPC | |
| 서브넷 | `ticket-ecs-private-2c` **하나만** | 측정 조건을 2c로 고정 |
| 보안 그룹 | `ticket-ecs-host-sg` | |
| 퍼블릭 IP 자동 할당 | 끔 | 비공개 서브넷 |
| 모니터링 | Container Insights 끔 | AWS 쪽 유료. 컨테이너 지표는 Datadog이 모은다(E-12-8) |

  → **생성**. 1~2분 뒤 CloudFormation이 끝나면 클러스터가 생긴다.
- **확인**: 클러스터 → **인프라** 탭에 용량 공급자 하나가 보인다.
- **기록**: 콘솔이 만든 Auto Scaling 그룹·시작 템플릿·용량 공급자의 이름.

### F-2. 측정용 시작 템플릿 고치기

- **무엇**: 서버 설계도에 세 가지를 더한다: `role=measure` 태그, ECS 속성, 메타데이터 설정.
- **왜**
  - **`role` 태그**: Datadog이 서버를 "측정용"으로 구분해 대시보드·알림을 건다. ECS에서는 서버 이름이 매번 달라서 이름으로
    찾을 수 없다(E-12-6).
  - **ECS 속성 `role`**: 나중에 "이 서비스는 이 묶음 서버에만"처럼 배치 조건을 걸 때 쓴다.
  - **메타데이터에서 태그 허용**: Datadog 에이전트가 서버 태그를 서버 안에서 바로 읽게 한다.
  - **응답 홉 제한 2**: 에이전트는 컨테이너 안에서 메타데이터 주소를 부른다. 컨테이너 네트워크를 한 번 더 거치므로 기본값 1로는
    응답이 돌아오지 않는다.
- **어떻게**: EC2 콘솔 → **시작 템플릿** → F-1이 만든 템플릿 선택 → **작업 → 템플릿 수정(새 버전 생성)**
  1. **리소스 태그** → 태그 추가: 키 `role`, 값 `measure`, 리소스 유형 **인스턴스**
  2. **고급 세부 정보**
     - "메타데이터에서 태그 허용": **활성화**
     - "메타데이터 응답 홉 제한": **2**
     - **사용자 데이터** 맨 끝에 한 줄을 추가한다(이미 있는 `ECS_CLUSTER=ticket` 줄은 그대로 둔다).
       ```bash
       echo 'ECS_INSTANCE_ATTRIBUTES={"role":"measure"}' >> /etc/ecs/ecs.config
       ```
  3. **템플릿 버전 생성** → 템플릿 화면에서 **작업 → 기본 버전 설정** → 방금 버전
  4. EC2 → **Auto Scaling 그룹** → F-1의 그룹 → 편집 → 시작 템플릿 버전이 **Default**(또는 Latest)인지 확인
- **확인**: 시작 템플릿의 기본 버전 번호가 올라갔다.

### F-3. 기타용 서버 묶음

- **무엇**: FE와 queue-scheduler가 올라갈 t3.small 서버 묶음.
- **왜**: 측정 대상이 아닌 것을 측정용 서버에 같이 두면 CPU를 나눠 써서 숫자가 흐려진다(E-2). 기타용은 측정 대상이 아니라 크레딧형
  t3도 괜찮다.
- **어떻게**
  1. **시작 템플릿**: EC2 → 시작 템플릿 → F-2 템플릿 선택 → **작업 → 템플릿에서 시작 템플릿 생성**(복사)
     - 이름 `ticket-misc-lt`
     - 인스턴스 유형 `t3.small`
     - 태그 `role` = `misc`
     - 사용자 데이터의 속성 값을 `misc`로 바꾼다.
  2. **Auto Scaling 그룹**: EC2 → Auto Scaling 그룹 → **생성**
     - 이름 `ticket-misc-asg`, 시작 템플릿 `ticket-misc-lt`(기본 버전)
     - VPC 기본, 서브넷 `ticket-ecs-private-2c`
     - 원하는 0 · 최소 0 · 최대 1
     - **인스턴스 축소 보호 활성화** 체크. 이유: 용량 공급자가 "태스크가 도는 서버를 지우지 마라"를 지키려면 필요하다.
  3. **용량 공급자**: ECS → 클러스터 `ticket` → **인프라** 탭 → **용량 공급자 생성**
     - 이름 `ticket-misc-cp`, Auto Scaling 그룹 `ticket-misc-asg`
     - 관리형 조정: **켬**, 목표 용량 100%
     - 관리형 종료 보호: **켬**
- **기록**: 시작 템플릿 ID, Auto Scaling 그룹 이름, 용량 공급자 이름.

---

## G. 💰 ALB(약 30분)

### G-1. 대상 그룹 3개

- **무엇**: ALB가 요청을 넘길 대상 목록. Core, queue-api, FE 각각 하나.
- **왜**
  - ECS 서비스는 태스크가 뜨면 자기 IP를 여기에 **자동으로 등록**하고, 내리면 빼낸다. 그래서 대상 유형을 **IP 주소**로 한다
    (`awsvpc`는 태스크마다 IP가 있다).
  - **상태 확인**: 정상이 아닌 태스크에는 요청을 보내지 않는다.
  - **등록 취소 지연 40초**: 태스크를 내릴 때 처리 중인 요청이 끝날 시간을 준다. 기본 300초는 배포를 쓸데없이 늦춘다(D1-2).
- **어떻게**: EC2 콘솔 → **대상 그룹** → **대상 그룹 생성**
  1. 대상 유형: **IP 주소**, 이름·프로토콜·포트는 아래 표, VPC 기본 VPC, 프로토콜 버전 HTTP1
  2. 상태 검사 경로는 아래 표
  3. 다음 → 대상 등록은 **비워 둔 채** 생성(ECS가 등록한다)
  4. 만든 그룹 → **속성** 탭 → 편집 → **등록 취소 지연 40초** → 저장

| 이름 | 포트 | 상태 검사 경로 | 비고 |
| --- | --- | --- | --- |
| `ticket-core-tg` | 8080 | `/actuator/health/readiness` | 준비가 끝난 Core에만 보낸다 |
| `ticket-queue-tg` | 8090 | `/actuator/health` | queue는 readiness 경로를 켜지 않았다 |
| `ticket-fe-tg` | 3000 | `/` | 성공 코드 `200-399`(첫 화면이 리디렉션일 수 있다) |

- **기록**: 대상 그룹 ARN 3개.

### G-2. ALB `ticket-alb`

- **무엇**: 사용자의 모든 요청이 처음 닿는 곳.
- **왜**: nginx가 하던 일을 맡는다(E-9).
  - HTTPS 처리: ACM 인증서. certbot이 필요 없어진다.
  - 주소·경로별로 나눠 보내기
  - 고장 난 태스크 빼기
- **어떻게**: EC2 콘솔 → **로드 밸런서** → **로드 밸런서 생성** → **Application Load Balancer**
  1. 이름 `ticket-alb`, 체계 **인터넷 경계**, IP 주소 유형 IPv4
  2. VPC 기본 VPC, 매핑: **2a, 2c를 체크하고 각각 공개 서브넷**(`172.31.0.0/20`, `172.31.32.0/20`) 선택. ALB는 영역 두 곳이 필요하다.
  3. 보안 그룹 `ticket-alb-sg`. 기본 보안 그룹은 뺀다.
  4. 리스너: 프로토콜 **HTTPS**, 포트 443, 기본 작업 → 전달 대상 `ticket-fe-tg`
  5. 보안 리스너 설정: 인증서 소스 **ACM**, 인증서 `oneticket.site`, 보안 정책 기본값
  6. **로드 밸런서 생성** → 상태가 `Active`가 될 때까지 기다린다.
- **확인**: ALB 상세 화면의 **DNS 이름**(`ticket-alb-....elb.amazonaws.com`)을 메모한다. I단계에서 쓴다.
- **기록**: ALB ARN, 443 리스너 ARN.

### G-3. 443 리스너 규칙

- **무엇**: 요청을 어디로 보낼지 정하는 규칙. 위에서부터 먼저 맞는 규칙을 쓴다.
- **왜**: nginx의 `location` 설정과 queue 서버의 별도 주소를 ALB 하나로 합친다(E-9, E-10).
- **어떻게**: ALB → **리스너 및 규칙** 탭 → `HTTPS:443` → **규칙 추가**를 아래 순서로 한다. 우선순위 숫자가 작을수록 먼저다.

| 우선순위 | 조건 | 작업 | 왜 |
| --- | --- | --- | --- |
| 10 | 호스트 헤더 `queue.oneticket.site` 또는 `queue-state.oneticket.site` | `ticket-queue-tg`로 전달 | 대기열 주소는 queue-api로 |
| 20 | 경로 `/health` | 고정 응답 200, 본문 `ok` | nginx가 주던 외부 확인용 주소 유지 |
| 30 | 경로 `/api/*` 또는 `/ws` 또는 `/ws/*` | `ticket-core-tg`로 전달 | API와 WebSocket은 Core로 |
| 기본 | 나머지 | `ticket-fe-tg`로 전달(G-2에서 설정) | 화면은 FE로 |

### G-4. 80 리스너

- **왜**: `http://`로 들어온 사용자를 `https://`로 보낸다. nginx가 하던 일이다.
- **어떻게**: ALB → 리스너 및 규칙 → **리스너 추가** → HTTP 80, 기본 작업 **URL로 리디렉션** → HTTPS, 포트 443, 상태 코드 301 → 추가.

---

## H. 태스크 정의와 서비스(약 40분)

### H-1. 태스크 정의 5개

- **무엇**: 컨테이너 실행 설명서. 이미지, CPU·메모리, 환경 변수, 비밀값 이름, 로그 설정을 담는다.
- **왜 JSON으로**: 화면 입력보다 정확하고, 나중에 앱 저장소로 그대로 옮긴다(E-11-4).
- **어떻게**: ECS 콘솔 → **태스크 정의** → **새 태스크 정의 생성 → JSON을 사용하여 새 태스크 정의 생성** →
  [부록 2](#부록-2-태스크-정의)의 JSON을 붙여 넣고 `<...>`를 실제 값으로 바꾼다 → 생성. 다섯 개를 이 순서로 만든다.
  1. `datadog-agent`
  2. `ticket-queue-scheduler`
  3. `ticket-queue-api`
  4. `ticket-be`
  5. `ticket-fe`

### H-2. 서비스 5개

- **무엇**: "이 태스크 정의로 N개를 늘 유지하라"는 약속.
- **왜**
  - 태스크가 죽으면 다시 띄우고, 대상 그룹에 등록·해제한다.
  - 용량 공급자를 통해 **필요한 서버를 자동으로 띄운다.** 서비스를 만들면 서버가 0대에서 저절로 늘어나는 것을 볼 수 있다.
- **어떻게**: ECS → 클러스터 `ticket` → **서비스** 탭 → **생성**. 아래 순서로 만든다. 에이전트를 먼저 띄워야 앱이 뜰 때 Datadog
  소켓이 준비돼 있다.

| 순서 | 서비스 | 컴퓨팅 옵션 | 원하는 태스크 | 네트워킹(VPC 기본, 퍼블릭 IP 끔) | 로드 밸런싱 |
| --- | --- | --- | --- | --- | --- |
| 1 | `datadog-agent` | **시작 유형 EC2**, 서비스 유형 **데몬** | 서버마다 1 | 없음(bridge) | 없음 |
| 2 | `ticket-queue-scheduler` | 용량 공급자 전략: `ticket-misc-cp` | 1 | 서브넷 `ticket-ecs-private-2c`, `ticket-scheduler-task-sg` | 없음 |
| 3 | `ticket-queue-api` | 용량 공급자 전략: F-1 측정용 | 1 | 2c, `ticket-queue-task-sg` | 기존 ALB, 리스너 443, 기존 대상 그룹 `ticket-queue-tg`, 상태 확인 유예 120초 |
| 4 | `ticket-be` | 용량 공급자 전략: F-1 측정용 | 1 | 2c, `ticket-core-task-sg` | 기존 ALB, 리스너 443, `ticket-core-tg`, **상태 확인 유예 180초** |
| 5 | `ticket-fe` | 용량 공급자 전략: `ticket-misc-cp` | 1 | 2c, `ticket-fe-task-sg` | 기존 ALB, 리스너 443, `ticket-fe-tg`, 상태 확인 유예 60초 |

  데몬을 뺀 네 서비스의 **배포 옵션**은 다음과 같다(E-11-5).
  - 롤링 업데이트, 최소 실행 작업 100%, 최대 실행 작업 200%: 새 것을 먼저 띄우고 옛 것을 내린다.
  - **배포 회로 차단기 사용 + 실패 시 롤백**: 새 태스크가 계속 정상이 안 되면 직전 설명서로 자동으로 되돌린다.
  - **상태 확인 유예**: Core는 켜지는 데 약 152초가 걸린다(D1-3). 유예가 없으면 켜지는 중에 ALB가 고장으로 보고 태스크를 죽였다
    살리기를 반복한다.
- **확인**: EC2 화면에 `role=measure` 서버 2대(Core 1 + queue-api 1)와 `role=misc` 서버 1대가 뜨고, 서비스마다 실행 중 태스크가
  원하는 수와 같아진다. 서버 부팅 + 앱 기동으로 5분쯤 걸린다.

---

## I. 주소 연결(Cloudflare, 약 10분)

- **무엇**: `oneticket.site`, `queue`, `queue-state` 주소를 ALB로 옮긴다.
- **왜 시험용 주소가 아니라 주 주소로**: FE 이미지는 API 주소 `https://oneticket.site`를 빌드 때 넣었고, 카카오 로그인도 이 주소로
  돌아온다. 시험용 주소로는 로그인부터 끝까지 확인할 수 없다. 실사용자가 없고 옛 서버는 꺼져 있으니 확인하는 동안만 옮기고,
  끝나면 되돌린다(J-3).
- **어떻게**
  1. Cloudflare → `oneticket.site` → **DNS** → 지금 레코드 세 개(`oneticket.site` A, `queue` A, `queue-state`)의 값을 기록 파일에
     적는다.
  2. 아래처럼 고친다.

| 이름 | 유형 | 대상 | 프록시 | TTL |
| --- | --- | --- | --- | --- |
| `oneticket.site` | CNAME | ALB DNS 이름 | **끔**(회색 구름) | 1분 |
| `queue` | CNAME | ALB DNS 이름 | 끔 | 1분 |
| `queue-state` | CNAME | ALB DNS 이름 | **켬**(주황 구름, `/state` 캐시 규칙 유지) | 자동 |

  - 최상위 이름(`oneticket.site`)에도 CNAME을 쓸 수 있다. Cloudflare가 알아서 평탄화한다.
  - 프록시를 끄는 이유: 측정 요청이 Cloudflare의 봇 차단·지연 없이 ALB로 바로 가게 한다(E-10).
- **확인**: 1~2분 뒤 `nslookup oneticket.site`가 ALB 주소의 IP를 돌려준다.

---

## J. 확인과 정리

### J-1. 동작 확인

| 확인 | 어디서 | 정상이면 |
| --- | --- | --- |
| 대상 상태 | EC2 → 대상 그룹 3개 → 대상 탭 | 모두 healthy |
| 화면·로그인 | 브라우저 `https://oneticket.site` | 열리고 카카오 로그인이 끝까지 됨 |
| 예매 흐름 | 공연 → 좌석 선택 → 주문 | 주문 화면까지 감 |
| 대기열 | 대기열이 있는 회차 | join → 순번 → enter |
| 실시간 알림 | 좌석 화면 두 개를 열고 한쪽에서 선택 | 다른 쪽 화면에 반영 |
| Datadog | 호스트 목록, APM, 로그 | `role:measure`·`role:misc` 호스트, `ticket-be`·`ticket-queue-api` 추적, 컨테이너 로그, `container.*` 지표 |

### J-2. 15초 멈춤 확인(E-12-4)

- **왜**: 11/10에 Datadog 에이전트의 `docker` 체크가 15초마다 CPU를 1코어씩 뺏어 측정이 흔들렸다. 같은 일이 ECS 서버에서도
  없는지 측정 전에 본다.
- **어떻게**: EC2 → 인스턴스 → `role=measure` 서버 하나 → **연결 → Session Manager → 연결** → 무부하 상태에서 실행:

```bash
top -b -d 1 -n 60 | grep -E '^top|dockerd|containerd|java|agent'
```

- **정상이면**: 15초 간격으로 `dockerd`·`containerd`가 튀지 않는다. 튀면 `docker exec`로 에이전트 상태(`agent status`)를 보고
  `docker` 체크가 정말 꺼졌는지 확인한다.

### J-3. 💰 정리(그날 작업을 끝낼 때)

| 순서 | 할 일 | 왜 |
| --- | --- | --- |
| 1 | ECS 서비스 4개(데몬 제외)의 원하는 태스크를 0으로 | 태스크가 없어지면 용량 공급자가 서버를 0대로 줄인다. EC2 화면에서 서버가 사라지는지 본다 |
| 2 | ALB `ticket-alb` 삭제(대상 그룹은 남김) | 켜 둔 시간만큼 요금. 대상 그룹은 무료 |
| 3 | NAT `ticket-nat` 삭제 → 삭제 끝난 뒤 탄력적 IP **릴리스** | 둘 다 시간 요금. 붙은 곳 없는 탄력적 IP도 요금이 나간다 |
| 4 | ElastiCache 2개 삭제(최종 백업 만들지 않음) | 시간 요금. 데이터는 다음에 켤 때 새로 시작해도 된다(E-6) |
| 5 | Cloudflare 레코드를 I-1에 적은 값으로 되돌림 | 옛 서버로 다시 측정할 수 있게 |
| 6 | RDS 중지 | 지금과 같다 |

- **남겨 두는 것(무료)**: 서브넷, 경로 표, S3 엔드포인트, 보안 그룹, IAM 역할, ECR, SSM, 클러스터, 시작 템플릿, Auto Scaling 그룹
  (0대), 용량 공급자, 대상 그룹, 태스크 정의, 서비스(0개). Terraform으로 가져올 때 이것들을 그대로 쓴다.
- **다음 날 확인**: Billing → 청구서에서 NAT·ALB·ElastiCache 요금이 멈췄는지 본다.

---

## 다음: Terraform으로 가져오기

2026-11-16~17에 마쳤다. 지금 원본은 [`ops/terraform`](../../ops/terraform/README.md)이고, 켜고 끄기는
`terraform apply -var on=true|false`로 한다. 아래는 그때 따른 순서다.

1. 상태 파일용 S3 버킷을 만든다(버전 관리 켬). 이유: 상태 파일을 잃으면 Terraform이 만든 것을 지울 수 없다(E-4).
2. `ticket/ops/terraform`에 `import` 블록을 적는다. 기록 파일의 ID를 쓴다.
3. 💰 리소스까지 켜 둔 상태에서 `terraform plan -generate-config-out=generated.tf`를 실행하면 실제 설정이 담긴 코드가 나온다.
4. 정리한다.
   - 기본값 지우기, 변수로 빼기
   - 💰 리소스에 `count = var.on ? 1 : 0`
   - RDS·기본 VPC·ACM은 읽기만
   - ECS 서비스는 태스크 정의 변경을 무시
5. `terraform plan`에서 바꿀 것 0개가 나오면 코드와 실제가 같다.
6. `on=false`로 지우고 `on=true`로 다시 만들어 J-1을 반복한다. 이번엔 Terraform이 새로 만든 것이라 이게 진짜 검증이다.

## 부록 1. 실행 역할 인라인 정책

`ticket-core-exec` 예시다. 다른 역할은 `Resource`의 경로만 D-2 표대로 바꾼다. SSM은 AWS 기본 키로 암호화하므로 KMS 권한은 따로
필요 없다.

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

## 부록 2. 태스크 정의

Java 서비스는 모두 같은 모양이다.
- Datadog에는 Unix 소켓으로 보낸다(E-12-2).
- 로그 파일 크기에 상한을 둔다(E-12-3).
- 종료 대기는 40초다(D4-1).

`<...>`는 실제 값으로 바꾼다. 비밀이 아닌 환경 변수의 값은 지금 서버의 env 파일에서 그대로 옮긴다.

### Datadog 에이전트(데몬)

Datadog 공식 예시(`datadog-agent-ecs-apm-uds.json`)에 세 가지를 더했다.
- 로그 수집
- `docker` 체크 끄기: 빈 폴더 연결, E-12-4
- EC2 태그 수집: `role` 태그, E-12-6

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

확인할 것 두 가지가 있다.
- 서버에 없는 폴더(`/opt/datadog-agent/empty-docker.d`)를 Docker가 빈 폴더로 만들어 연결하는지
- `docker` 체크가 실제로 꺼졌는지: 서버에서 `docker exec <에이전트 컨테이너> agent status`의 체크 목록에 `docker`가 없어야 한다

### Core(`ticket-be`)

CPU 1792·메모리 2560은 c6i.large 한 대에 Core가 **하나만** 들어가게 잡은 값이다. ECS는 CPU 1코어를 1024 단위로 세서 c6i.large는
2048이다. 에이전트 100 + Core 1792 = 1892이고, 남은 156으로는 Core가 하나 더 뜨지 못한다.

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

`core-api.env.txt`에서 옮길 비밀이 아닌 키(있는 것만): `SPRING_PROFILES_ACTIVE`, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`ADMISSION_TOKEN_*`(비밀 키 제외), `APP_AUTH_*`, `APP_CORS_ALLOWED_ORIGINS`, `GOOGLE_CLIENT_ID`, `KAKAO_CLIENT_ID`,
`JWT_*_EXPIRATION_SECONDS`, `OAUTH2_*_REDIRECT_URI`, `WORKER_ENABLED`. 옛 Oracle wallet 볼륨은 옮기지 않는다.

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
- `environment`
  - `DD_SERVICE=ticket-queue-scheduler`
  - `QUEUE_*` 일곱 개: queue-api와 **같은 값**. 다르면 둘이 shard·slot을 다르게 계산한다.
  - 소켓·`JAVA_TOOL_OPTIONS`는 Core와 같다.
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

- `command`는 FE 이미지의 시작 명령(`pnpm start` = `next start`)을 바꿔, 연결 유지 시간을 ALB 유휴 시간(60초)보다 길게 둔다(E-9).
  Node 기본값 5초로는 ALB가 닫힌 연결에 요청을 보내 가끔 502가 난다. FE 저장소는 고치지 않는다.
- 기타용 서버(t3.small, CPU 2048·메모리 약 1.9GB)에는 에이전트 100/512 + scheduler 256/512 + FE 512/768이 들어간다.
