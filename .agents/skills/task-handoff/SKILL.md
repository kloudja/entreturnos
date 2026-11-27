---
name: task-handoff
description: Transfer or resume a significant EntreTurnos task across sessions, tools (Codex, Antigravity, Gemini) or worktrees. Use for unfinished work, integration or independent review.
---

1. Locate the task in `docs/tasks/`. Create its record from the [template](../../../docs/tasks/TEMPLATE.md) if needed, and check [the collaboration guide](../../../docs/collaboration.md) for ownership and integration rules.
2. Verify repository state before editing or handing off: run `git status --short --branch`, `git rev-parse HEAD`, `git worktree list` and `git diff <base-sha>...HEAD` (plus `git diff` / `git diff --cached` for uncommitted work). Identify overlapping file or schema ownership before writing.
3. Record actual changes, commands executed and outcomes, skipped or unavailable checks, unresolved owner decisions and one exact next action. When docs, skills or instructions changed, run `python -B scripts/check-foundation.py` after staging new files so links and discovery metadata stay valid in a fresh clone.
4. Link evidence by repository path or commit SHA and mark local-only evidence explicitly. Keep private workbooks, URLs, tokens, signing files and sensitive logs out of the record. On resumption, verify the handoff against the actual checkout, preserve uncommitted changes and obtain applicable authorisation before merging, pushing or publishing.
