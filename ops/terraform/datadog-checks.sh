# RDS·Redis 점검 전용 Datadog 에이전트의 시작 명령(E-12-5). ecs-datadog-checks.tf가 컨테이너 command로 넘긴다.
# 서버 기본 체크(cpu·disk 등)는 그 서버의 데몬 에이전트가 이미 보내므로 지우고, 점검 둘만 남긴다.
# 주소와 비밀번호는 태스크 정의의 환경 변수·secrets로 받는다. 이 파일에 값을 넣지 않는다.
set -e
conf=/etc/datadog-agent/conf.d
find "$conf" \( -name '*.default' -o -name 'auto_conf.yaml' \) -delete

mkdir -p "$conf/redisdb.d"
cat > "$conf/redisdb.d/conf.yaml" <<EOF
init_config:
instances:
  - host: $CORE_REDIS_HOST
    port: 6379
    tags: [redis:core, env:prod]
  - host: $QUEUE_REDIS_HOST
    port: 6379
    tags: [redis:queue, env:prod]
EOF

# 비밀번호(SSM /ticket/prod/datadog/POSTGRES_PASSWORD)가 없으면 postgres 점검은 건너뛴다.
if [ -n "$DD_PG_PASSWORD" ]; then
  pw=$(printf %s "$DD_PG_PASSWORD" | sed "s/'/''/g")
  mkdir -p "$conf/postgres.d"
  cat > "$conf/postgres.d/conf.yaml" <<EOF
init_config:
instances:
  - host: $DD_PG_HOST
    port: 5432
    username: datadog
    password: '$pw'
    dbname: ticket_core_db
    ssl: ${DD_PG_SSL:-require}
    dbm: false
    tags: [env:prod, service:ticket-core-db]
EOF
  chmod 600 "$conf/postgres.d/conf.yaml"
fi

exec /bin/entrypoint.sh
