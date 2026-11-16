#!/usr/bin/env bash
# 태스크 정의 JSON을 채워 새 버전으로 등록하고 ECS 서비스를 그 버전으로 바꾼 뒤 결과를 기다린다(scale-out-decisions E-11-4·5).
# 사용: ecs-deploy.sh <태스크 정의 JSON> <서비스 이름> <이미지 URI>
# 필요한 환경 변수: AWS_REGION, ECS_CLUSTER, GITHUB_SHA. 이미지 URI의 레지스트리 앞자리가 계정 ID다.
set -euo pipefail

template="$1"
service="$2"
image="$3"
account="${image%%.*}"
timeout_seconds="${ECS_DEPLOY_TIMEOUT_SECONDS:-1800}"

# 공개 저장소라 JSON에는 계정 ID·이미지·커밋 대신 자리 표시만 둔다.
rendered="$(mktemp)"
sed -e "s|<IMAGE>|${image}|g" -e "s|<COMMIT>|${GITHUB_SHA}|g" -e "s|<ACCOUNT_ID>|${account}|g" "$template" >"$rendered"
if grep -q '<[A-Z_]*>' "$rendered"; then
  echo "::error::$template 에 채우지 못한 자리 표시가 남았다: $(grep -o '<[A-Z_]*>' "$rendered" | sort -u | tr '\n' ' ')"
  exit 1
fi

task_definition="$(aws ecs register-task-definition --cli-input-json "file://${rendered}" \
  --query 'taskDefinition.taskDefinitionArn' --output text)"
echo "등록: ${task_definition##*/}"

# 꺼져 있으면(개수 0) ALB가 지워져 대상 그룹이 ALB에 붙어 있지 않다. 그 상태의 서비스는 AWS가 갱신을 거절하므로
# 등록만 하고 끝낸다. 다음에 켤 때 Terraform이 서비스를 최신 태스크 정의로 맞춘다(ops/terraform/ecs.tf).
desired="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$service" \
  --query 'services[0].desiredCount' --output text)"
if [ "$desired" = "0" ]; then
  echo "꺼져 있어(원하는 태스크 0) 서비스는 바꾸지 않았다. 다음에 켜면 ${task_definition##*/}로 뜬다"
  exit 0
fi

deployment="$(aws ecs update-service --cluster "$ECS_CLUSTER" --service "$service" --task-definition "$task_definition" \
  --query 'service.deployments[?status==`PRIMARY`]|[0].id' --output text)"

# 회로 차단기가 되돌리면 이 배포는 FAILED가 되거나 목록에서 빠진다.
deadline=$((SECONDS + timeout_seconds))
while true; do
  state="$(aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$service" \
    --query "services[0].deployments[?id=='${deployment}']|[0].rolloutState" --output text)"
  case "$state" in
    COMPLETED)
      echo "배포 완료: $service → ${task_definition##*/}"
      exit 0
      ;;
    FAILED | None)
      echo "::error::$service 새 태스크가 정상이 되지 않아 ECS가 직전 버전으로 되돌렸다(상태 $state)"
      aws ecs describe-services --cluster "$ECS_CLUSTER" --services "$service" \
        --query 'services[0].events[:10].[createdAt,message]' --output text || true
      exit 1
      ;;
  esac
  if ((SECONDS >= deadline)); then
    echo "::error::$service 배포가 ${timeout_seconds}초 안에 끝나지 않았다(상태 $state). ECS 화면에서 직접 본다"
    exit 1
  fi
  sleep 15
done
