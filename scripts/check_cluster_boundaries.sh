#!/usr/bin/env bash
# Agent 集群隔离门禁：集群模块不得依赖主 agent 模式的思考档位 / /logic 斜杠体系。
# 只查 import 语句与 /logic 字面量（不查注释里提到名字的讨论文字）。
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

TARGETS=(
  "core/cluster-model/src/main"
  "core/cluster-cognition/src/main"
  "core/cluster-tools/src/main"
  "core/cluster-engine/src/main"
  "app/src/main/kotlin/com/apex/agent/cluster"
  "app/src/main/kotlin/com/apex/agent/ui/screen/cluster"
)

# 禁止出现在集群代码里的符号（思考档位体系 + /logic 命令体系 + 其实现类）
FORBIDDEN_IMPORT='com\.apex\.agent\.(slash|thinking)\.'
FORBIDDEN_SYMBOL='(CodeThinkingLevel|ThinkingLevel|DeepThinkingLevel|AdaptiveThinkingSelector|ThinkingSignalAnalyzer|LoomTurnMachine|CourierLegDispatcher|ThinkingLine|LogicCommand)'

fail=0
for target in "${TARGETS[@]}"; do
  dir="$ROOT/$target"
  [ -d "$dir" ] || { echo "✗ 集群目录不存在（门禁未实际执行）：$target"; exit 2; }
  # 1) import 语句里出现 slash / thinking 包
  while IFS= read -r line; do
    echo "✗ 集群代码 import 了主模式包：$line"
    fail=1
  done < <(grep -rnE "^import ${FORBIDDEN_IMPORT}" "$dir" --include='*.kt' || true)
  # 2) import 语句里出现思考档位符号
  while IFS= read -r line; do
    echo "✗ 集群代码 import 了思考档位符号：$line"
    fail=1
  done < <(grep -rnE "^import .*\b${FORBIDDEN_SYMBOL}\b" "$dir" --include='*.kt' || true)
  # 3) /logic 字面量（斜杠命令路由）
  while IFS= read -r line; do
    echo "✗ 集群代码出现 /logic 字面量：$line"
    fail=1
  done < <(grep -rn '"/logic' "$dir" --include='*.kt' || true)
done

if [ "$fail" -ne 0 ]; then
  echo "✗ Agent 集群隔离门禁失败：见上方违例。集群是独立工作面，不接思考档位与 /logic。"
  exit 1
fi
echo "✓ Agent 集群隔离门禁通过：${#TARGETS[@]} 个目标目录无思考档位 / slash-logic 依赖。"
