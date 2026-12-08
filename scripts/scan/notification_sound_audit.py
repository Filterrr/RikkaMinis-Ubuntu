#!/usr/bin/env python3
"""
Notification cue audit — 列出每条通知渠道「会不会自己出声」。

不是 fail/pass 门禁，是给人看的清单：『这条渠道该不该响』是设计判断，机器判不了；
但『有哪些渠道在响』是机械事实，机器必须能一眼列清 —— 上一个 bug（关了铃声还有）
就是因为这件事在仓库里没有单一视图，散在十几个文件里各写各的。

Usage: python3 scripts/scan/notification_sound_audit.py <repo_root>
Exit code: 0（审计工具）；发现会出声的渠道时打 ⚠️ 提示手工确认。
"""
import re
import sys
import os

KOTLIN_ROOT = "src/android/app/src/main/java/com/openminis/app/"

# 渠道 id 表达式（常量名或字面量）→ 人能读的字符串
CONST_RE = re.compile(r'\b(?:const\s+)?val\s+(\w+)\s*(?::\s*String)?\s*=\s*"([^"]+)"')


def strip_comments(src: str) -> str:
    s = re.sub(r'""".*?"""', '""', src, flags=re.S)
    s = re.sub(r'//[^\n]*', '', s)
    s = re.sub(r'/\*.*?\*/', '', s, flags=re.S)
    return s


def split_top_level(args: str):
    """按顶层逗号切参数 —— 括号里的逗号不算分隔符。

    别用 args.split(',')：getString(R.string.a, b) 会被切碎，
    切碎后 cid 就变成一段乱七八糟的文本。
    """
    out, depth, cur = [], 0, []
    for ch in args:
        if ch in '([{':
            depth += 1
        elif ch in ')]}':
            depth -= 1
        if ch == ',' and depth == 0:
            out.append(''.join(cur).strip())
            cur = []
            continue
        cur.append(ch)
    if cur:
        out.append(''.join(cur).strip())
    return [re.sub(r'\s+', ' ', p) for p in out]


def scan_file(path: str):
    """返回 [(cid_raw, importance, sound_muted, vib_off)]。

    关键点：`\\bNotificationChannel\\s*\\(` 里的词边界是必须的。
    少了它，`getNotificationChannel(` 的尾部也会被匹配成一次构造调用 —— 第一版
    就是这么把审计表整个打成垃圾的（渠道 id 全是 "?" / "channel"）。
    """
    src = open(path, encoding="utf-8").read()
    masked = strip_comments(src)
    out = []
    for m in re.finditer(r'\bNotificationChannel\s*\(', masked):
        i = m.end() - 1  # at '('
        depth, j = 0, i
        while j < len(masked):
            if masked[j] == '(':
                depth += 1
            elif masked[j] == ')':
                depth -= 1
                if depth == 0:
                    break
            j += 1
        parts = split_top_level(masked[i + 1:j])
        if len(parts) < 3:      # NotificationChannel(id, name, importance)
            continue
        cid = parts[0]
        imp = parts[2]
        if 'IMPORTANCE_' not in imp:
            continue
        # 声音/振动开关写在紧跟的 .apply { } 里
        tail = masked[j:j + 900].replace(' ', '')
        out.append((cid, imp.split('.')[-1], 'setSound(null' in tail,
                    'enableVibration(false)' in tail))
    return out


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "."
    src_dir = os.path.join(root, KOTLIN_ROOT)
    if not os.path.isdir(src_dir):
        print("!! kotlin source dir not found:", src_dir)
        return 1

    rows = []
    for dirpath, _, filenames in os.walk(src_dir):
        for fn in sorted(filenames):
            if not fn.endswith(".kt"):
                continue
            path = os.path.join(dirpath, fn)
            rel = os.path.relpath(path, root).replace(KOTLIN_ROOT, "")
            consts = dict((n, v) for n, v in CONST_RE.findall(
                open(path, encoding="utf-8").read()))
            for cid_raw, imp, muted, vib_off in scan_file(path):
                cid = consts.get(cid_raw, cid_raw.strip('"'))
                soundless = imp in ('IMPORTANCE_LOW', 'IMPORTANCE_MIN', 'IMPORTANCE_NONE')
                rows.append((cid, imp, muted, vib_off, rel, muted or soundless))

    rows = sorted(set(rows))
    quiet = [r for r in rows if r[5]]
    loud = [r for r in rows if not r[5]]

    print("=" * 76)
    print("通知渠道声音审计")
    print("=" * 76)
    print(f"\n共 {len(rows)} 条渠道定义：静默 {len(quiet)}，会出声 {len(loud)}\n")

    if loud:
        print("⚠️  会自己出声的渠道（默认/高重要性且未 setSound(null,null)）")
        print("    声音归系统「通知」音量管，app 内无法调节。其中若有一条承载高频、")
        print("    或非用户主动触发的通知，就是「关了铃声还有」的复发点。\n")
        for cid, imp, muted, vib_off, rel, _ in loud:
            print(f"    - {cid:<32} {imp:<8} {rel}")
        print()

    print("静默渠道：")
    for cid, imp, muted, vib_off, rel, _ in quiet:
        why = []
        if muted:
            why.append('setSound(null)')
        if vib_off:
            why.append('无振动')
        if imp in ('IMPORTANCE_LOW', 'IMPORTANCE_MIN', 'IMPORTANCE_NONE'):
            why.append(imp)
        print(f"    - {cid:<32} {', '.join(why):<26} {rel}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
