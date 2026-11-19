#!/usr/bin/env bash
# 두 버전 동시 비교용 배포(docs/plans/core-cpu-ab-plan.md P1). Core 서비스 하나에 아무 커밋이나 띄운다.
# 사용: bash scripts/ab-deploy.sh <ticket-be|ticket-be-canary> <커밋 또는 브랜치>
#
# - 운영 배포 workflow는 master만 배포할 수 있어서(ops/terraform/github.tf) 비교할 후보는 이 PC가 이미지를 올린다.
#   ECR에 그 커밋 이미지가 이미 있으면(master 배포분) 빌드를 건너뛴다.
# - 태스크 정의는 그 커밋의 ops/ecs/ticket-be.json으로 만든다. 후보가 환경 변수를 바꾸면 그것도 함께 비교된다.
#   이름은 ticket-be-ab다. ticket-be 최신 버전이 바뀌면 다음 terraform apply가 기본 서비스를 그 버전으로 바꾸기 때문이다.
# - 제자리 배포(최소 0%, 최대 100%)로 바꿔 태스크가 같은 서버에 다시 뜨게 한다. 서버가 바뀌면 그날 잰 서버 차이를 쓸 수 없다.
# - 비교가 끝나면 terraform apply -var on=true ... 로 기본 서비스를 ticket-be 최신 버전과 원래 배포 설정으로 되돌린다.
#   비교하는 동안 master에 push하지 않는다(배포 workflow가 기본 서비스를 바꾼다).
set -euo pipefail

service="${1:?서비스 이름(ticket-be 또는 ticket-be-canary)}"
ref="${2:?커밋 또는 브랜치}"
case "$service" in ticket-be | ticket-be-canary) ;; *) echo "알 수 없는 서비스: $service" >&2; exit 1 ;; esac

export AWS_REGION=ap-northeast-2 ECS_CLUSTER=ticket
repo_root="$(git rev-parse --show-toplevel)"
sha="$(git -C "$repo_root" rev-parse --verify "${ref}^{commit}")"
registry="$(aws sts get-caller-identity --query Account --output text).dkr.ecr.${AWS_REGION}.amazonaws.com"
image="${registry}/ticket-be:${sha}"
work="$(mktemp -d)"
trap 'git -C "$repo_root" worktree remove --force "$work/src" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT

if aws ecr describe-images --repository-name ticket-be --image-ids "imageTag=${sha}" >/dev/null 2>&1; then
  echo "ECR에 있음: ${sha:0:8}"
else
  echo "빌드: ${sha:0:8}"
  git -C "$repo_root" worktree add --detach "$work/src" "$sha" >/dev/null
  (cd "$work/src" && ./gradlew bootJar --no-daemon -q)
  aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" >/dev/null
  docker build -q -t "$image" "$work/src" >/dev/null
  docker push -q "$image"
fi

git -C "$repo_root" show "${sha}:ops/ecs/ticket-be.json" | sed 's/"family": "ticket-be"/"family": "ticket-be-ab"/' >"$work/task.json"
grep -q '"family": "ticket-be-ab"' "$work/task.json" || { echo "태스크 정의 이름을 바꾸지 못했다" >&2; exit 1; }

aws ecs update-service --cluster "$ECS_CLUSTER" --service "$service" \
  --deployment-configuration minimumHealthyPercent=0,maximumPercent=100 >/dev/null
GITHUB_SHA="$sha" bash "$repo_root/.github/scripts/ecs-deploy.sh" "$work/task.json" "$service" "$image"
