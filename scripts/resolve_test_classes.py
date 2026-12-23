#!/usr/bin/env python3
"""Resolve JUnit test classes to their fully-qualified names and files.

The local test harness needs BOTH views of the test tree:

  --all            every Subagent test class, fully qualified
  --files          every file that declares a Subagent test class
  <ClassName>     the fully-qualified name of one class
  --file <Class>   the file that DECLARES that class

Why this exists
---------------
A test FILE may declare more than one test CLASS. The harness used to
resolve a class by FILE NAME, so a class whose name differed from its
file was never compiled and never ran — it was green locally and red in
CI. That is the worst possible failure mode for a local harness: it hides
a failure exactly when the failure is real.

Resolving by DECLARATION makes the two views agree: the file that
declares the class is the file that gets compiled, and the class list
comes from the same scan.
"""

import os
import re
import sys

CLASS_RE = re.compile(
    r"^(?:public\s+|internal\s+|open\s+|abstract\s+|sealed\s+)*"
    r"(?:class|object|interface)\s+([A-Za-z_]\w*)",
    re.M,
)
PKG_RE = re.compile(r"^package\s+([\w.]+)", re.M)


def _walk(root):
    for dirpath, _dirs, files in os.walk(root):
        for fn in sorted(files):
            if fn.endswith(".kt"):
                yield os.path.join(dirpath, fn)


def _read(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except Exception:
        return ""


# Tests that belong to the sub-agent subsystem but are NOT named
# "Subagent*Test", so the name filter leaves them out. They are still
# compiled and run: the filter is a naming convention, not a boundary.
#
# [fix/scheduler-test-api-after-merge] `ToolOutputRedactionTest` came in
# with PR #80 and was never compiled locally — the filter decided what
# to COMPILE as well as what to RUN — and it failed to compile in CI
# after the scheduler's API changed underneath it.
EXTRA_TEST_NAMES = {
    "AssistantQuestionSchemaTest",
    "AssistantQuestionUiContractTest",
    # [feat/assistant-question-badges] 待答跳转/徽标的纯逻辑 + 接线守卫。
    "PendingQuestionNavigationTest",
    "PendingQuestionBadgesContractTest",
    # [fix/memory-upstream-guards] 上游三件记忆防护 + XSessionDiag 的回归。
    "MemoryUpstreamGuardTest",
    # Memory/SOUL parser regression tests share the same pure JVM harness.
    "SoulStoreTest",
    # [T-ask-user-timeout] 持久化行把 withTimeoutOrNull 丢了那次回归的守卫。
    "AssistantQuestionTimeoutTest",
    # Offline tool policy and boot/reset wiring must run locally too.
    "BundledDownloadToolsTest",
    "ToolOutputRedactionTest",
    "ToolOutputRedactionWiringTest",
    # [feat/scheduled-agent] Scheduled-task tests live in the scheduled
    # package but cover the sub-agent runtime they reuse (headless host).
    "ScheduledAgentTaskTest",
    # [T-prompt-assembler] Pure-JVM tests for the agent system prompt tail.
    # Not named "Subagent*" because the prompt is the MAIN agent's, but it
    # is compiled by the same harness (no android.jar needed).
    "SystemPromptAssemblerTest",
    "SystemPromptAssemblerWiringTest",
    # [feat/main-agent-plan-mode] Plan gate is the MAIN agent's, pure JVM.
    "PlanModeGateTest",
    "PlanModeWiringTest",
    "PlanModeRosterParityTest",
    "PlanModeNewSessionResetTest",
    # [T-notif-cue-silence] 通知提示音策略 + 「任务通知默认关闭」的接线守卫。
    # 都不是 Subagent 命名的，但是同一套纯 JVM 编译链能跑的。
    "NotificationCuePolicyTest",
    "NotificationDefaultOffTest",
    # [P0-artifacts] 成果底座。名字不带 Subagent，必须显式加白名单，
    # 否则本地既不编译也不执行 —— 历史上 PlanMode/通知测试都踩过这坑。
    "ArtifactPathPolicyTest",
    "ArtifactFileResolverTest",
    "SessionComposerDraftTest",
    "ArtifactBlobStoreTest",
    "ArtifactBlobGarbageCollectorTest",
    "ArtifactTreeScanTest",
    "VersionDiffTest",
    "SelectiveRollbackTest",
    "ArtifactMigrationTest",
    "ArtifactMimeTest",
    "EditCanvasDraftTest",
    "ArtifactWiringTest",
    # [P0-artifacts-fix] PARTIAL 扫描不得产出删除。
    "ArtifactPartialScanTest",
    # [P2-project-space-fix] 项目根下的产物必须被识别为受管。
    "ArtifactProjectRootTest",
    # [P0/P4 fix] 空文件是合法内容；局部改写只动选区。
    "ArtifactBlobStoreEmptyFileTest",
    "SelectiveEditDiffTest",
    # [P2-project-space] 项目空间。同样不带 Subagent 前缀。
    "ProjectPolicyTest",
    "ProjectMigrationTest",
    "ProjectStoreTest",
    # [P2-project-space-fix] 项目根跨会话共享。
    "ProjectSharedRootTest",
    # [P2-project-space-fix] 项目 Skills 白名单语义。
    "ProjectSkillsAllowTest",
    "ProjectPromptBudgetTest",
    # [P3-workflow] 验收器 / 模板 / 运行状态机 / 编解码 / 迁移。
    "AccessibilityQueriesTest",
    "AcceptanceEngineTest",
    "WorkflowRunStateTest",
    "WorkflowCodecTest",
    "WorkflowMigrationTest",
    "WorkflowWiringTest",
    "WorkflowRunnerTest",
    # [P3-workflow] 删除模板：在途 run 必须拒绝 + 删除顺序固定。
    "WorkflowTemplateDeleteTest",
    # [P4-workflow-fix] 执行器等终态/按 attempt 区分的行为测试。
    "SubagentStepExecutorTest",
    "WorkflowArtifactBindingTest",
    "WorkflowRestoreContractTest",
    "RestoreReviewTest",
    "RestoreInspectionTest",
    "BackupRestoreFilesTest",
    "BackupPackageReaderTest",
    "BackupBlobStoreTest",
    "BackupFormatToleranceTest",
    "BackupExtendedSectionsTest",
    "ConfigBackupExtendedWiringTest",
    "ChunkedFallbackContractTest",
    "AutoUpdatePolicyTest",
    "UpdateReleaseParserTest",
    "UpdateReleaseLiveJsonTest",
    "AboutUpdateWiringTest",
    # 抽屉原位搜索与七天筛选，同一条本地回归链必须能跑到。
    "DrawerSessionFilterTest",
    "DrawerSearchWiringTest",
    "DrawerProjectFilterTest",
    "DrawerProjectWiringTest",
    "ProjectSessionQueryTest",
    "PorcelainLayoutWiringTest",
    "PorcelainDrawerPresentationTest",
    # [T-agent-file-tools] 纯 JVM 的 glob/grep/html/usage 格式化核心测试。
    "GlobCoreTest",
    "GrepCoreTest",
    "HtmlTextTest",
    "AppDataFormatTest",
    # [perf/runtime-memory-optimizations] PDF/chat paging/VM LRU/image sampling.
    "PdfPreviewMemoryTest",
    "ImageBudgetSamplingTest",
    # [fix/session-title-garbled] 会话标题清洗器：乱码/代理项/转义/XML 泄漏。
    "SessionTitleSanitizerTest",
    "ChatPagingLogicTest",
    "ChatRetentionPolicyTest",
    "ProjectPromptCacheTest",
    "PdfPageRangeTest",
    "ClientSpoofSettingsTest",
    "ClientSpoofWiringTest",
}


def scan(root, want_subagent_only=True):
    """Yield (fqn, path) for every test class found under root."""
    for path in _walk(root):
        text = _read(path)
        pkg = PKG_RE.search(text)
        if not pkg:
            continue
        for m in CLASS_RE.finditer(text):
            name = m.group(1)
            if not name.endswith("Test"):
                continue
            if want_subagent_only and "Subagent" not in name \
                    and name not in EXTRA_TEST_NAMES:
                continue
            yield pkg.group(1) + "." + name, path


def all_test_files(root):
    """Yield every test SOURCE file under root, whatever it is named.

    [fix/scheduler-test-api-after-merge] The source selection used to be
    driven by the same "Subagent" name filter as the class selection, so
    a test file whose class was NOT called a Subagent test was never
    compiled locally. `ToolOutputRedactionTest` — which came in with
    PR #80 — was one of them, and it stayed uncompiled until CI tried to
    build the whole test source set.

    That is how a compile error survives: the local chain compiles a
    SUBSET, the CI chain compiles ALL of it, and the gap is invisible
    until a merge.

    The class filter is a reasonable way to decide what to RUN. It is
    not a reasonable way to decide what to COMPILE. A broken import or
    a renamed method has to be caught by the local chain too, whether
    or not the local chain intends to run that test.
    """
    for path in _walk(root):
        if path.endswith(".kt"):
            yield path


def main(argv):
    root = None
    mode = "class"
    want = ""
    args = list(argv[1:])
    while args:
        a = args.pop(0)
        if a == "--all":
            mode = "all"
        elif a == "--files":
            mode = "files"
        elif a == "--all-files":
            mode = "all-files"
        elif a == "--file":
            mode = "file"
            want = args.pop(0) if args else ""
        elif root is None:
            root = a
        else:
            want = a
    # `--file` takes the class name right after the flag, so the ROOT can
    # land in either position depending on how the caller writes it. The
    # resolver is used from a shell script, so accept both orders rather
    # than making the caller remember one.
    if mode == "file" and root and want:
        # `root` may actually be the class name and `want` the root.
        if not os.path.isdir(root) and os.path.isdir(want):
            root, want = want, root
    if not root:
        sys.stderr.write(
            "usage: resolve_test_classes.py <root> "
            "[--all|--files|--all-files|--file] [Class]\n"
        )
        return 2

    entries = list(scan(root))

    if mode == "all":
        for fqn, _path in entries:
            print(fqn)
        return 0

    if mode == "all-files":
        for path in all_test_files(root):
            print(path)
        return 0

    if mode == "files":
        seen = set()
        for _fqn, path in entries:
            if path not in seen:
                seen.add(path)
                print(path)
        return 0

    for fqn, path in entries:
        if fqn == want or fqn.rsplit(".", 1)[-1] == want:
            if mode == "file":
                print(path)
            else:
                print(fqn)
            return 0
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
