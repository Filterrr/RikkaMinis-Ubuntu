#!/usr/bin/env python3
"""Guards against the class of bug CI caught in PR #152:

    OpenAIProvider.kt:955  Unresolved reference 'eventReceivedAtNanos'

A `LLMStreamChunk.Text(...)` call referenced a timestamp declared later in the
same function. Local syntax-only checks cannot see it (the braces balance, the
call is well-formed) and a full Gradle compile needs the Android SDK, so the
only feedback used to be CI.

This check is deliberately narrow and textual: inside each provider function
body, any `val <name> = System.nanoTime()` declaration must appear BEFORE its
first use as a bare identifier. It is not a general Kotlin parser — it just
refuses to let "use before declare" of the timing stamp slip through again.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

PROVIDERS = [
    "provider/openai/OpenAIProvider.kt",
    "provider/anthropic/AnthropicProvider.kt",
    "provider/gemini/GeminiProvider.kt",
    "provider/antigravity/AntigravityProvider.kt",
]

DECL = re.compile(r"\bval\s+(?P<name>[A-Za-z_]\w*)\s*=\s*System\.nanoTime\(\)")


def find_root(start: Path) -> Path:
    for cand in (start, *start.parents):
        for rel in ("src/android/app/src/main/java/com/openminis/app", "src/main/java/com/openminis/app"):
            if (cand / rel).is_dir():
                return cand / rel
    raise SystemExit("production source root not found")


def strip_comments(text: str) -> str:
    """Blank out comments but keep line numbers stable."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            out.append("  ")
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                out.append("\n" if text[i] == "\n" else " ")
                i += 1
            if i + 1 < n:
                out.append("  ")
                i += 2
        elif c == '"':
            # Keep string bodies; a timestamp name inside a literal is not a use,
            # but quoting them out would shift nothing, so just copy verbatim.
            out.append(c)
            i += 1
            while i < n:
                if text[i] == "\\" and i + 1 < n:
                    out.append(text[i : i + 2])
                    i += 2
                    continue
                out.append(text[i])
                if text[i] == '"':
                    i += 1
                    break
                i += 1
        else:
            out.append(c)
            i += 1
    return "".join(out)


def check_file(path: Path, rel: str) -> list[str]:
    raw = path.read_text(encoding="utf-8")
    code = strip_comments(raw)
    raw_lines = raw.splitlines()
    code_lines = code.splitlines()

    problems: list[str] = []
    decls = []  # (line_no, name)
    for idx, line in enumerate(code_lines, start=1):
        for m in DECL.finditer(line):
            decls.append((idx, m.group("name")))

    if not decls:
        problems.append(f"{rel}: no producer-side System.nanoTime() stamp found at all")
        return problems

    for decl_line, name in decls:
        use_re = re.compile(rf"(?<![\w.]){re.escape(name)}(?![\w])")
        first_use = None
        for idx, line in enumerate(code_lines, start=1):
            if idx == decl_line:
                continue
            # Skip the declaration line itself and any other declaration of the
            # same name (shadowing in an inner scope is a different function).
            if re.search(rf"\bval\s+{re.escape(name)}\b", line):
                continue
            if use_re.search(line):
                first_use = idx
                break
        if first_use is not None and first_use < decl_line:
            snippet = raw_lines[first_use - 1].strip()
            problems.append(
                f"{rel}:{first_use}: uses '{name}' before it is declared at line {decl_line}"
                f"  ->  {snippet[:120]}"
            )
    return problems


def main() -> int:
    root = find_root(Path.cwd().resolve())
    problems: list[str] = []
    for rel in PROVIDERS:
        p = root / rel
        if not p.is_file():
            problems.append(f"{rel}: missing")
            continue
        problems.extend(check_file(p, rel))

    if problems:
        print("❌ provider timing stamp used before declaration:")
        for p in problems:
            print("   " + p)
        return 1
    print("✅ provider timing stamps are declared before first use")
    return 0


if __name__ == "__main__":
    sys.exit(main())
