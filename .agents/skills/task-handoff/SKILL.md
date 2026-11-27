---
name: task-handoff
description: Transfer or resume a significant EntreTurnos task across sessions, tools or worktrees. Use for unfinished work, integration or independent review.
---

1. Locate the task in `docs/tasks/`. Create its record from the [template](../../../docs/tasks/TEMPLATE.md) if needed.
2. Compare `git status --short --branch`, `git rev-parse HEAD`, `git worktree list` and the task diff against its base. Identify overlapping ownership before writing. Consult the [working agreement](../../../docs/collaboration.md) for integration.
3. Record actual changes and checks, any unresolved owner decision and one exact next action. Link evidence by repository path or commit. Identify local-only evidence. Keep sensitive logs and identifiable rosters out.
4. On resumption, verify the record against the checkout. Preserve uncommitted changes. Obtain applicable approval for remote actions.
