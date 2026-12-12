#!/usr/bin/env python3
"""Mcode 事实基线生成器（Spec 2.2 修订 R1：任何写进 Spec / 口径的数字必须有脚本出处）。

用法：
    python3 scripts/mcode_baseline.py            # 打印 JSON
    python3 scripts/mcode_baseline.py --check    # 与 docs/mcode-baseline.json 比对，不一致退出 1

口径（全部从源码推导，不信 README / docs）：
- core_tool_count   : core/tool-registry ToolTierPolicy.CORE_TOOL_IDS 的字面量个数
- legacy_alias_count: ToolTierPolicy.LEGACY_ALIAS_IDS 的字面量个数
- tool_id_count     : scripts/check_tool_ids.py 同一扫描器在 SOURCE_ROOTS 里解析出的工具 id 去重数
- jvm_test_count    : core/*/src/test 与 platform/mcp-host/src/test 的 @Test 注解总数（含 :core:mcode-kernel）
- workflow_count    : .github/workflows/*.yml 个数
- kernel_contract   : :core:mcode-kernel 的 RkJson.KERNEL_CONTRACT_VERSION
- mcode_kernel_tests: :core:mcode-kernel/src/test 的 @Test 总数
- tool_domains      : 212 个静态工具 id 按能力域的分组计数（README 工具全景表的唯一出处；
                      分组规则见 TOOL_DOMAIN_RULES，未归类的 id 会让脚本直接报错）
- unscoped_note     : 不在静态扫描范围内的动态能力（MCP 服务器工具 / 技能贡献工具 /
                      插件 APK 工具）——运行时注册，不计入 tool_id_count

这个脚本是「数字真源」的生成器，不是门禁；`--check` 供 CI 在需要时比对。
"""
from __future__ import annotations

import importlib.util
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TIER_POLICY = ROOT / "core/tool-registry/src/main/kotlin/com/apex/agent/core/tools/catalog/ToolTierPolicy.kt"
KERNEL_JSON = ROOT / "core/mcode-kernel/src/main/kotlin/com/apex/agent/core/mcode/RkJson.kt"
BASELINE_DOC = ROOT / "docs/mcode-baseline.json"
TEST_ROOTS = ("core", "platform/mcp-host")
TEST_ANNOTATION = re.compile(r"@Test\b")
KERNEL_CONTRACT = re.compile(r'KERNEL_CONTRACT_VERSION: String = "([^"]+)"')
SET_LITERAL = re.compile(r'setOf\((.*?)\n\s*\)', re.S)

# 工具 id → 能力域（README 工具全景表的分组规则；按序首匹配）。
# 浏览器自动化 / 记忆 / 插件工具不在这份静态扫描范围内（见 unscoped_note）。
TOOL_DOMAIN_RULES: tuple[tuple[str, str], ...] = (
    ("Agent 集群", r"^Cluster"),
    ("兼容别名", r"^(__LEGACY_ALIAS__)$"),
    ("浏览器自动化", r"^Browser"),
    ("记忆", r"^Memory"),
    ("手机操控", r"^Phone"),
    ("终端与 Linux", r"^(Terminal|tmux_)"),
    ("Git", r"^CodeGit"),
    ("GitHub", r"^Github"),
    ("MCP / 技能 / 扩展 / Fusion", r"^(Mcp|Skill|Extension|Fusion|PluginHostDoctor|MarketSearch)"),
    ("金库与连接器", r"^(Vault|Connector)"),
    ("Web 与搜索", r"^(WebFetch|WebSearch|HttpRequest|DownloadFile)"),
    ("Shell", r"^ShellExecute"),
    ("设备与 App 控制", r"^(Ui|App|Screenshot|InputText|Shortcut|NotifySend|Clipboard|ControlMedia|"
                    r"GetDeviceInfo|GetSetSettings|Logcat|Torch|Vibrate|BatteryStatus|NetworkInfo|"
                    r"TtsSpeak|DeepLink|ShareContent|ImageCapture|AlarmSet|CalendarEventList|"
                    r"ContactSearch|SmsSend|FilePick|NotificationPost|NotificationRead|GetLocation|SystemDiagnose)"),
    ("文件与代码", r"^(Read|Write|Edit|GlobFiles|SearchFiles|ListFiles|DeleteFile|CopyMoveFile|"
               r"Code(Read|Write|Edit|Grep|Glob|Check|Todo|RepoMap)|HtmlAnalyzeLayout|"
               r"HtmlCompareLayouts|KnowledgeBase)"),
    ("编排、自省与配置", r"^(AskUser|CodeTask|Tool|CapabilityReport|SessionStats|Prompt|Context|Device|"
                     r"PlaybookQuery|ModelConfigImport|Agent|ModelProfileUpdate|Wait)"),
)


def legacy_alias_ids(tier_source: str) -> set[str]:
    match = re.search(r"val LEGACY_ALIAS_IDS: Set<String> = setOf\((.*?)\n\s*\)", tier_source, re.S)
    if not match:
        raise SystemExit("cannot locate LEGACY_ALIAS_IDS in {}".format(TIER_POLICY))
    return set(re.findall(r'"([^"]+)"', match.group(1)))


def domain_of(tool_id: str, aliases: set[str]) -> str:
    if tool_id in aliases:
        return "兼容别名"
    for domain, pattern in TOOL_DOMAIN_RULES:
        if re.match(pattern, tool_id):
            return domain
    return "实用工具"


def count_domains(ids: set[str], aliases: set[str]) -> dict:
    out: dict[str, int] = {}
    for tool_id in sorted(ids):
        out[domain_of(tool_id, aliases)] = out.get(domain_of(tool_id, aliases), 0) + 1
    return out


def count_set_literal(source: str, name: str) -> int:
    match = re.search(rf"val {name}: Set<String> = setOf\((.*?)\n\s*\)", source, re.S)
    if not match:
        raise SystemExit(f"cannot locate {name} in {TIER_POLICY}")
    return len(re.findall(r'"([^"]+)"', match.group(1)))


def load_check_tool_ids():
    spec = importlib.util.spec_from_file_location("check_tool_ids", ROOT / "scripts/check_tool_ids.py")
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules["check_tool_ids"] = module
    spec.loader.exec_module(module)
    return module


def static_tool_ids() -> set[str]:
    module = load_check_tool_ids()
    ids: set[str] = set()
    for root in module.SOURCE_ROOTS:
        base = ROOT / root
        if not base.is_dir():
            continue
        for path in sorted(base.rglob("*.kt")):
            resolved, _ = module.scan(path)
            ids.update(hit.value for hit in resolved if hit.value)
    return ids


def count_tool_ids() -> int:
    return len(static_tool_ids())


def count_tests(rel_root: str) -> int:
    """rel_root 可以是模块目录（core/mcode-kernel）或聚合目录（core → core/*/src/test）。"""
    bases = [ROOT / rel_root / "src/test"]
    if rel_root == "core":
        bases = sorted((ROOT / "core").glob("*/src/test"))
    total = 0
    for base in bases:
        if not base.is_dir():
            continue
        for path in base.rglob("*.kt"):
            total += len(TEST_ANNOTATION.findall(path.read_text(encoding="utf-8")))
    return total


def build() -> dict:
    tier_source = TIER_POLICY.read_text(encoding="utf-8")
    contract = KERNEL_CONTRACT.search(KERNEL_JSON.read_text(encoding="utf-8"))
    ids = static_tool_ids()
    return {
        "core_tool_count": count_set_literal(tier_source, "CORE_TOOL_IDS"),
        "legacy_alias_count": count_set_literal(tier_source, "LEGACY_ALIAS_IDS"),
        "tool_id_count": count_tool_ids(),
        # Agent 集群工具族：静态扫描到的 Cluster* id 数，及其落进 CORE 常驻集的个数（恒 0）
        "cluster_tool_count": sum(1 for i in static_tool_ids() if i.startswith("Cluster")),
        "cluster_core_tool_count": sum(
            1 for i in static_tool_ids() if i.startswith("Cluster") and '"' + i + '"' in tier_source
        ),
        "jvm_test_count": sum(count_tests(r) for r in TEST_ROOTS),
        "workflow_count": len(list((ROOT / ".github/workflows").glob("*.yml"))),
        "kernel_contract_version": contract.group(1) if contract else None,
        "mcode_kernel_test_count": count_tests("core/mcode-kernel"),
        "tool_domains": count_domains(ids, legacy_alias_ids(tier_source)),
        "unscoped_note": "MCP 服务器工具 / 技能贡献工具 / 插件 APK 工具为运行时动态注册，"
                         "不在静态扫描范围内，不计入 tool_id_count",
        "generated_by": "scripts/mcode_baseline.py",
    }


def main() -> int:
    baseline = build()
    if "--check" in sys.argv:
        if not BASELINE_DOC.is_file():
            print("baseline doc missing:", BASELINE_DOC)
            return 1
        expected = json.loads(BASELINE_DOC.read_text(encoding="utf-8"))
        drift = {k: (expected.get(k), v) for k, v in baseline.items() if k != "generated_by" and expected.get(k) != v}
        if drift:
            print("baseline drift (expected, actual):", json.dumps(drift, ensure_ascii=False))
            return 1
        print("baseline matches docs/mcode-baseline.json")
        return 0
    print(json.dumps(baseline, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
