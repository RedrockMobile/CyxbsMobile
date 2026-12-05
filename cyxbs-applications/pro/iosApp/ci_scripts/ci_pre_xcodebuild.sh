#!/bin/sh
set -eu

# 测试执行使用单独的 Runner，在 test-without-building 阶段启动回环服务。
if [ "${CI_XCODE_SCHEME:-}" != "CyxbsMockTests" ] ||
   [ "${CI_XCODEBUILD_ACTION:-}" != "test-without-building" ]; then
  exit 0
fi

scripts_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
# Cloud 会把自定义变量转发给 XCTest，脚本直接使用 workflow 中配置的变量名。
base_url=${CYXBS_MOCK_TEST_BASE_URL:?请在课表测试 workflow 中设置测试后端地址}
case "$base_url" in
  http://127.0.0.1:[0-9]*) port=${base_url#http://127.0.0.1:} ;;
  *) echo 'error: 课表测试后端地址必须是带端口的 HTTP 回环地址。' >&2; exit 1 ;;
esac

# ci_scripts 里的链接让 Cloud 在无源码的测试阶段仍能读取共用脚本和 fixture。
log=${TMPDIR:-/tmp}/cyxbs-mock-test.log
nohup python3 "$scripts_dir/mock-test-server.py" serve --port "$port" \
  --fixture "$scripts_dir/mock-test-course.json" </dev/null >"$log" 2>&1 &
server_pid=$!
attempt=0
while [ "$attempt" -lt 15 ] && kill -0 "$server_pid" 2>/dev/null; do
  if curl --noproxy '*' --fail --silent --max-time 1 "$base_url/health" >/dev/null; then
    exit 0
  fi
  attempt=$((attempt + 1))
  sleep 1
done

echo 'error: 课表 Mock 后端启动失败。' >&2
cat "$log" >&2
exit 1
