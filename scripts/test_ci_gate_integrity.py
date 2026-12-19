#!/usr/bin/env python3
# ═══════════════════════════════════════════════════════════════════════════════
# test_ci_gate_integrity.py —— CI 质量门的「不许回退」契约
#
# 背景（#353 剩余子项）：CI 里几条门禁曾把失败判成绿灯、或把校验换成覆盖，
# 让问题静默通过。这些不是「代码 bug」，是**门禁自身的可靠性**问题，一旦
# 回退就没有任何机制能发现。本套件把现状钉住：
#
#   ② KSP/Hilt 失败不得 exit 0（Hilt codegen 失败时 APK 缺 Dagger 组件，
#      装上去崩在启动期）；`daemon has terminated`（基础设施故障）必须单列
#      并硬失败，不能被并进「pre-existing Hilt 问题」放行。
#   ⑥ 每个 Gradle job 不得再用 `gradle wrapper --gradle-version X` 覆盖仓库里
#      已提交的 wrapper（会让本地/CI/发布产物版本脱钩且无告警）；必须是校验。
#   ⑧ check_code_quality.sh 的 xargs grep 必须带 -H（末批只剩一个文件时
#      命中行没有 `file:` 前缀，后续注释过滤与定位全部失配）。
#   ⑩ fetch_rootfs.sh 坏档必须自愈（删除重下），且计数变量非数字时归一为 0
#      （`[ "" -eq N ]` 会报 integer expression expected）。
#   ⑪ changelog-gate.yml 的 git diff 输出必须先落变量再 grep，不许直连管道：
#      大 PR 下 `git diff | grep -q` 让 git 吃 SIGPIPE，pipefail 把管道判失败，
#      步骤 1 的 `!` 反转成「未触碰代码」放行（#1004 实际静默跳过门禁），步骤 3
#      同型管道则反向误报缺片段。契约 = 静态（无管道 + 两处变量捕获）+ 行为
#      （在真实的大 diff 夹具上执行工作流里的原始脚本，五条路径逐一钉住）。
#
# 用法：python3 scripts/test_ci_gate_integrity.py
# 退出码：0 通过 / 1 违反契约
# ═══════════════════════════════════════════════════════════════════════════════
import os
import pathlib
import re
import shlex
import subprocess
import sys
import tempfile

try:
    import yaml  # type: ignore
except ImportError:  # ⑪ 行为契约要读出 YAML 里的 run 脚本；缺失时该项显式不通过
    yaml = None  # type: ignore

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
CI = REPO_ROOT / ".github" / "workflows" / "ci.yml"
QUALITY = REPO_ROOT / "scripts" / "check_code_quality.sh"
ROOTFS = REPO_ROOT / "scripts" / "fetch_rootfs.sh"
VERIFY_WRAPPER = REPO_ROOT / ".github" / "actions" / "verify-wrapper" / "action.yml"
CHANGELOG_GATE = REPO_ROOT / ".github" / "workflows" / "changelog-gate.yml"

failures = []


# ── ⑪ 夹具：name-only 列表必须远超管道缓冲 ───────────────────────────────────
# Linux 管道缓冲默认 64KB：写满后 git 阻塞，等 grep 读走才继续。只要列表更长、且
# 首行就命中，`grep -q` 必然在读第一口后退出，git 随即吃 SIGPIPE（退出码 141）
# —— 旧写法的回退在这个夹具上是确定性的，不靠碰运气。
PIPE_BUFFER = 64 * 1024
BIG_DIR = "pad_" + "0" * 96
BIG_FILES = 1500
FRAGMENT = ".changelog/unreleased/20261220-000000-fixture.md"


def check(name: str, ok: bool, detail: str = "") -> None:
    if ok:
        print(f"  ✓ {name}")
    else:
        print(f"  ✗ {name}" + (f"\n      {detail}" if detail else ""))
        failures.append(name)


def read(p: pathlib.Path) -> str:
    return p.read_text(encoding="utf-8", errors="replace") if p.is_file() else ""


def strip_comments(text: str) -> str:
    """去掉整行注释（`#` 开头，允许前导空白）。

    必须做：这些契约本身就在注释里引述旧写法（「旧实现此处 exit 0」「旧实现
    每 job 跑 gradle wrapper ...」），不剥注释会把说明文字误判成违规。
    """
    return "\n".join(
        line for line in text.splitlines()
        if not line.lstrip().startswith("#")
    )


def _git(repo: pathlib.Path, *args: str) -> str:
    """在夹具仓库里跑 git；系统/全局配置一律隔离，结果只取决于夹具本身。"""
    env = dict(os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
               GIT_CONFIG_SYSTEM=os.devnull)
    result = subprocess.run(
        ["git", "-C", str(repo), *args], env=env, capture_output=True, text=True,
        encoding="utf-8", errors="replace", timeout=60,
    )
    if result.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} 失败：{result.stderr.strip()[-300:]}")
    return result.stdout.strip()


def _build_fixture(root: pathlib.Path, head_paths: list[str]) -> tuple[str, str]:
    """空基线提交 + 一个含 head_paths 的提交；返回 (base, head)。"""
    _git(root, "init", "-q", "-b", "main")
    for key, value in (("user.name", "Fixture"), ("user.email", "fixture@example.invalid"),
                       ("commit.gpgsign", "false")):
        _git(root, "config", key, value)
    _git(root, "commit", "-q", "--allow-empty", "-m", "base")
    base = _git(root, "rev-parse", "HEAD")
    for rel in head_paths:
        path = root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("fixture\n", encoding="utf-8")
    _git(root, "add", "-A")
    _git(root, "commit", "-q", "-m", "head")
    return base, _git(root, "rev-parse", "HEAD")


def _big_code_paths() -> list[str]:
    return [f"{BIG_DIR}/file_{i:04d}.kt" for i in range(BIG_FILES)]


def _run_changelog_step(repo: pathlib.Path, base: str, head: str, labels: str
                        ) -> subprocess.CompletedProcess:
    """在夹具仓库上执行 changelog-gate.yml 第 3 步的原始 run 脚本。

    与 runner 同口径：bash -e -o pipefail。`${{ github.repository }}` 先替换成
    常量（该脚本只用到这一个表达式）；gh 用桩替代（按 labels 回显），不触网。
    """
    steps = yaml.safe_load(CHANGELOG_GATE.read_text(encoding="utf-8"))["jobs"]["gate"]["steps"]
    script = next(step["run"] for step in steps if "git diff --name-only" in step.get("run", ""))
    script = script.replace("${{ github.repository }}", "fixture/fixture")
    bin_dir = repo / "fake-bin"
    bin_dir.mkdir(exist_ok=True)
    stub = bin_dir / "gh"
    stub.write_text(f"#!/usr/bin/env bash\necho {shlex.quote(labels)}\n", encoding="utf-8")
    stub.chmod(0o755)
    env = dict(os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
               GIT_CONFIG_SYSTEM=os.devnull,
               PATH=f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}",
               PR_NUMBER="1", BASE_SHA=base, HEAD_SHA=head, GH_TOKEN="unused")
    return subprocess.run(
        ["bash", "--noprofile", "--norc", "-e", "-o", "pipefail", "-c", script],
        cwd=repo, env=env, capture_output=True, text=True, encoding="utf-8",
        errors="replace", timeout=120,
    )


def main() -> int:
    print("CI 质量门契约：")

    for p in (CI, QUALITY, ROOTFS):
        check(f"{p.name} 存在", p.is_file(), str(p))
    if not CI.is_file():
        return 1

    ci = strip_comments(read(CI))

    # ── ② KSP / daemon 不得绿灯 ────────────────────────────────────────────
    # 只看**独立成行**的 `exit 0`：echo 文案里出现 "exit 0" 字样（解释旧行为）
    # 不算违规，所以必须按行匹配而不是全文子串。
    ksp_block = re.search(
        r'if \[ "\$KSP_ERRORS" -gt 0 \]; then([\s\S]{0,1200}?)^\s*fi\s*$',
        ci, re.MULTILINE,
    )
    check("② 找到 KSP 失败分支", ksp_block is not None, "ci.yml 里没有 KSP_ERRORS 判定块")
    if ksp_block:
        branch = ksp_block.group(1)
        standalone_exit0 = [
            line for line in branch.splitlines() if line.strip() == "exit 0"
        ]
        check(
            "② KSP 失败分支不再 exit 0",
            not standalone_exit0,
            "KSP 失败后仍有独立 `exit 0` —— 绿灯误导（#353-②）",
        )
    check(
        "② KSP 失败分支显式 exit 1",
        re.search(r"KSP_ERRORS\"\s*-gt\s*0[\s\S]{0,900}?exit 1", ci) is not None,
        "找不到 KSP 失败 → exit 1 的分支",
    )
    check(
        "② daemon 崩溃单列计数",
        "DAEMON_CRASHES=" in ci,
        "没有 DAEMON_CRASHES —— daemon 崩溃会被并入 KSP 计数后放行",
    )
    check(
        "② daemon 崩溃硬失败",
        re.search(r"DAEMON_CRASHES\"\s*-gt\s*0[\s\S]{0,600}?exit 1", ci) is not None,
        "daemon 崩溃未 exit 1",
    )
    check(
        "② KSP 计数只匹配错误行（不把 w: 当 error）",
        "grep -cE \"^e: .*\\[ksp\\]|Error occurred in KSP\"" in ci,
        "KSP 计数仍是宽匹配（w: 也会被算成 error）",
    )

    # ── ⑥ wrapper 不得被 CI 覆盖 ───────────────────────────────────────────
    # #782：校验逻辑收编为 .github/actions/verify-wrapper 复合动作（ci/apk/
    # release/media-results 四条流水线共用，单一事实源）。本契约随之改为
    # 校验「ci.yml 引用收编动作 + 动作内确有校验步骤」，防回退语义不变。
    verify_action = read(VERIFY_WRAPPER)
    regen = re.findall(r"gradle wrapper --gradle-version", ci)
    regen_action = re.findall(r"gradle wrapper --gradle-version", strip_comments(verify_action))
    check("⑥ 无 `gradle wrapper --gradle-version` 覆盖调用", not regen and not regen_action,
          f"ci.yml {len(regen)} 处 / 复合动作 {len(regen_action)} 处 wrapper 重生成")
    check(
        "⑥ wrapper 版本校验走 verify-wrapper 复合动作",
        "uses: ./.github/actions/verify-wrapper" in ci
        and "Verify Gradle wrapper is in sync" in verify_action
        and "distributionUrl" in verify_action,
        "ci.yml 未引用收编复合动作，或动作缺版本校验步骤",
    )

    # ── ⑧ check_code_quality.sh 的 grep 必须带 -H ──────────────────────────
    q = strip_comments(read(QUALITY))
    # 只有「后续还要按 `file:line:` 前缀过滤」的 grep 才必须带 -H（xargs 末批
    # 只剩一个文件时 grep 会省掉文件名前缀，过滤器随即失配）。纯 `wc -l` 的
    # 审计行不需要 -H，不能一刀切要求。
    q_lines = q.splitlines()
    missing_h = []
    for idx, line in enumerate(q_lines):
        if "xargs grep -n " not in line:
            continue
        following = "\n".join(q_lines[idx:idx + 4])
        if "grep -v" in following or "grep -vE" in following:
            missing_h.append(idx + 1)
    check("⑧ 依赖前缀过滤的 xargs grep 都带 -H", not missing_h,
          f"缺 -H 的行号：{missing_h}")
    check(
        "⑧ Gate 3 仍带 -H（未回退）",
        "xargs grep -HnE" in q,
        "Gate 3 的 -H 丢了",
    )

    # ── ⑩ fetch_rootfs 坏档自愈 + 计数归一 ─────────────────────────────────
    r = strip_comments(read(ROOTFS))
    check(
        "⑩ 坏档删除而非 fail 退出",
        "is corrupt (digest/size mismatch) — deleting for re-download" in r,
        "verify_staged 仍直接 fail（坏档无法自愈）",
    )
    check(
        "⑩ 计数变量归一为数字",
        r.count("''|*[!0-9]*)") >= 2,
        "计数归一化不足 2 处（fetch 主流程 + --check 分支都要）",
    )

    # ── ⑪ changelog 门禁：git diff 先落变量，不许直连 grep 管道 ──────────────
    # 背景：#1004（两千余文件的包名迁移）在该门禁里打出「未触碰代码」绿灯——大 PR
    # 的 name-only 列表塞满管道后，`grep -q` 首个匹配即退出，git 吃 SIGPIPE，
    # pipefail 判管道失败，步骤 1 的 `!` 随之反转为真。小 PR 输出塞得下 64KB
    # 缓冲，所以从不暴露；回退若只是「改回管道」，静态看不出问题，必须真跑。
    gate = strip_comments(read(CHANGELOG_GATE))
    # 旧写法是「反斜杠续行 + 下一行接管道」，先折掉续行再按逻辑行判定。
    flat = re.sub(r"\\\n", " ", gate)
    piped = [line.strip() for line in flat.splitlines()
             if "git diff --name-only" in line and "|" in line]
    check("⑪ git diff --name-only 不再直连管道", not piped, "\n".join(piped))
    check(
        "⑪ 改动面 diff 先落变量",
        re.search(r'\w+=\$\(git diff --name-only "\$BASE_SHA"\.\.\."\$HEAD_SHA"\)', gate) is not None,
        "找不到 `CHANGED=$(git diff --name-only ...)` 形态的变量捕获",
    )
    check(
        "⑪ 新增面 diff 先落变量",
        re.search(r'\w+=\$\(git diff --name-only --diff-filter=A "\$BASE_SHA"\.\.\."\$HEAD_SHA"\)', gate)
        is not None,
        "找不到 `ADDED=$(git diff --name-only --diff-filter=A ...)` 形态的变量捕获",
    )
    check("⑪ skip-changelog 标签豁免仍在", "grep -qx 'skip-changelog'" in gate,
          "skip-changelog 豁免分支丢了")

    if yaml is None:
        check("⑪ 行为契约可执行（需要 PyYAML 读出 run 脚本）", False,
              "PyYAML 缺失：无法执行 changelog 门禁原始脚本，未实际验证")
    else:
        cases = [
            ("大 diff 改码无片段 → 必须红（#1004 静默放行的回退面）",
             _big_code_paths(), "", 1, "::error::"),
            ("大 diff 改码带片段 → 必须绿（步骤 3 同型管道的反向误报）",
             _big_code_paths() + [FRAGMENT], "", 0, "已携带更新日志片段"),
            ("大 diff 改码无片段 + skip-changelog → 豁免",
             _big_code_paths(), "skip-changelog", 0, "豁免"),
            ("小 diff 只改文档 → 未触碰代码", ["docs/notes.md"], "", 0, "未触碰代码"),
            ("小 diff 改码无片段 → 必须红", ["app/Main.kt"], "", 1, "::error::"),
        ]
        for name, paths, labels, want_rc, marker in cases:
            with tempfile.TemporaryDirectory() as tmp:
                try:
                    base, head = _build_fixture(pathlib.Path(tmp), paths)
                    result = _run_changelog_step(pathlib.Path(tmp), base, head, labels)
                except (RuntimeError, subprocess.SubprocessError, OSError, KeyError, StopIteration) as exc:
                    check(f"⑪ {name}", False, f"夹具/执行异常：{exc}")
                    continue
                detail = (f"rc={result.returncode}（期望 {want_rc}）\n"
                          f"      stdout: {result.stdout.strip()[-300:]}\n"
                          f"      stderr: {result.stderr.strip()[-300:]}")
                ok = result.returncode == want_rc and marker in result.stdout
                if name.startswith("大 diff 改码无片段 →"):
                    ok = ok and "未触碰代码" not in result.stdout
                check(f"⑪ {name}", ok, detail)

        # 夹具自检：必须真的超出管道缓冲，否则上面的「确定性 SIGPIPE」不成立。
        with tempfile.TemporaryDirectory() as tmp:
            base, head = _build_fixture(pathlib.Path(tmp), _big_code_paths())
            size = len(subprocess.run(
                ["git", "-C", tmp, "diff", "--name-only", f"{base}...{head}"],
                capture_output=True, timeout=60,
            ).stdout)
        check("⑪ 夹具 diff 输出至少是管道缓冲的 2 倍", size >= 2 * PIPE_BUFFER,
              f"name-only 输出仅 {size} 字节（缓冲 {PIPE_BUFFER}），SIGPIPE 不再确定")

    print()
    if failures:
        print(f"❌ {len(failures)} 项不通过")
        return 1
    print("✅ 全部通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
