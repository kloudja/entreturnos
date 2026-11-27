# IMP-01 — Verify Loures before expanding Precise

**Status:** awaiting a representative, authorised Loures sample or structure-preserving synthetic equivalent, plus the expected result for a chosen period. The owner confirms Alhandra and Forte da Casa work and wants to proceed with all three once Loures works. Source §§8–9, 12–15, decision P-02 in the [active roadmap](../roadmap.md).

**Ownership and dependencies.** Product owner supplies or approves the sample and expected interpretation. The next assigned import investigator owns this record and disjoint synthetic fixtures. Unclaimed. Baseline examined `879ade19aa6ec0413799782e236c8c68de21b8d7`. On claim record branch `task/imp-01-loures`, actual base SHA, worktree and integration owner. Reserve shared schema changes for the contract owner. Can run alongside KMP-01.

**Completed.** Checked the downloader, parser and the two configured Android slots. Neither a third slot nor a Loures-specific fixture is present in the audited tree. Do not infer a Google Sheets format, shift times or supported venue from the other two. [Code and integration gaps](../architecture.md)

**Acceptance.** Record the transport and format, period boundaries, headers, aliases, codes, breaks, off-days and expected personal intervals. Create synthetic positive, missing-period and ambiguous-person cases. Compare exact dates, codes, minutes and warnings. Test whether an existing parser already succeeds. Record the smallest adaptation and a user-confirmed representative result before claiming Loures support. Integration as a third workplace also needs independent configuration, persisted overrides, review/cancel, repeat and retention of existing local data on both existing sites.

**Evidence and next action.** No Loures import was run in this audit. Check for a sample explicitly designated for this task. If none is available, ask the owner for an anonymised example and its expected interpretation. Keep the original offline and private. Inspect it locally before proposing code changes.
