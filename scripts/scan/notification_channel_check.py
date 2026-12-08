#!/usr/bin/env python3
"""
Notification-channel guard — catch the two ways this repo has already shipped a
"sound is still playing after I turned it off" bug.

Check 1 (自删自建): a file that calls `deleteNotificationChannel(X)` and also
holds `CHANNEL_ID = "X"`. Deleting the id it then recreates turns the
"create only when the channel is missing" guard into a no-op, so the user's
per-channel sound/vibration override is wiped on every cold start. That is
strictly worse than the bug being fixed, and it compiles and passes unit tests —
only the packaged APK shows it.

Check 2 (覆盖用户设置): `createNotificationChannel(...)` invoked without a
preceding `getNotificationChannel(...) == null` / `!= null` guard in the same
function. Unconditionally recreating a channel resets whatever the user set in
system notification settings (Android only honours a user override over the
app's update within limits, and re-creating with the same importance does
re-apply the app's sound/vibration). This is the root cause of
"关了之后还有".

Usage: python3 scripts/scan/notification_channel_check.py <repo_root>
Exit code: 0 = clean, 1 = issues found
"""
import re
import sys
import os

KOTLIN_ROOT = "src/android/app/src/main/java/com/openminis/app/"

DELETE_RE = re.compile(r'deleteNotificationChannel\(\s*"([^"]+)"\s*\)')
CHANNEL_CONST_RE = re.compile(r'\bCHANNEL_ID\s*(?::\s*String)?\s*=\s*"([^"]+)"')
# 只认「向 NotificationManager 要创建」的调用（带点），不认本文件里同名的私有
# 辅助方法 —— 后者由它自己的函数体负责检查，否则调用方会被重复报一遍。
CREATE_RE = re.compile(r'\.\s*createNotificationChannel\s*\(')
GUARD_RE = re.compile(r'getNotificationChannel\s*\(')


def function_bodies(src: str):
    """Yield (name, body) for every `fun` block, matched by brace depth.

    Good enough for the shape used here: notification channels are always
    created inside a plain `fun`. Nested braces in strings are ignored by
    counting only braces that appear outside quotes/comments.
    """
    # Blank out comments and string literals first so brace counting is honest.
    masked = re.sub(r'""".*?"""', '""', src, flags=re.S)
    masked = re.sub(r'"(\\.|[^"\\\n])*"', '""', masked)
    masked = re.sub(r'//[^\n]*', '', masked)
    masked = re.sub(r'/\*.*?\*/', '', masked, flags=re.S)

    for m in re.finditer(r'\bfun\s+(?:<[^>]*>\s*)?(\w+)\s*\(', masked):
        name = m.group(1)
        start = masked.find('{', m.end())
        if start < 0:
            continue
        depth = 0
        i = start
        while i < len(masked):
            c = masked[i]
            if c == '{':
                depth += 1
            elif c == '}':
                depth -= 1
                if depth == 0:
                    yield name, src[start:i + 1], masked[start:i + 1]
                    break
            i += 1


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "."
    src_dir = os.path.join(root, KOTLIN_ROOT)
    if not os.path.isdir(src_dir):
        print("!! kotlin source dir not found:", src_dir)
        return 1

    problems = []
    checked_channels = 0
    checked_creates = 0

    for dirpath, _, filenames in os.walk(src_dir):
        for fn in sorted(filenames):
            if not fn.endswith(".kt"):
                continue
            path = os.path.join(dirpath, fn)
            rel = os.path.relpath(path, root)
            src = open(path, encoding="utf-8").read()

            # ── Check 1: delete-then-recreate the same channel id ────────────
            deleted = set(DELETE_RE.findall(src))
            own_ids = set(CHANNEL_CONST_RE.findall(src))
            for cid in sorted(deleted & own_ids):
                problems.append(
                    f"{rel}: 自己删自己 —— deleteNotificationChannel(\"{cid}\") 与 "
                    f"CHANNEL_ID = \"{cid}\" 是同一个 id。"
                    f"删除后紧跟的「缺失才创建」判断恒真，等于每次冷启动强制重置渠道，"
                    f"用户的静音/铃声覆盖每次都被清掉。新的渠道请换新 id。"
                )
            checked_channels += len(own_ids)

            # ── Check 2: unconditional createNotificationChannel ─────────────
            for name, _, masked_body in function_bodies(src):
                if not CREATE_RE.search(masked_body):
                    continue
                checked_creates += 1
                if GUARD_RE.search(masked_body):
                    continue
                problems.append(
                    f"{rel}: fun {name}() 里 createNotificationChannel 前没有 "
                    f"getNotificationChannel(...) 存在性判断。无条件重建渠道会把用户在系统"
                    f"设置里改过的声音/振动顶回去 —— 这就是「关了铃声之后还有」的根因。"
                    f"改成 `if (nm.getNotificationChannel(id) != null) return` 再创建。"
                )

    if problems:
        print(f"❌ {len(problems)} notification-channel problem(s):")
        for p in problems:
            print("   -", p)
        return 1

    print(f"✅ Notification channels OK ({checked_channels} 个 id, "
          f"{checked_creates} 处建渠道调用全部有存在性判断)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
