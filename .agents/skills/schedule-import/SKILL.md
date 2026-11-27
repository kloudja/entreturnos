---
name: schedule-import
description: Investigate a new EntreTurnos rota format or change identity matching, parser results, refresh, review or calendar reconciliation. Use synthetic fixtures to check what can safely be committed.
---

1. Start from the workplace and period in the [architecture audit](../../../docs/architecture.md) and the active task. Identify the actual transport, document type and existing parser. An XLSX exposed by a URL does not establish the originating service.
2. Use a representative synthetic workbook or locally authorised sample. Record structure, period, row ambiguity, codes, breaks and expected results without reproducing names, links or source rows. Establish which fields the document supports.
3. Trace acquisition, parsing, selection and acceptance separately. Exercise a homonym, an absent period, an explicit empty period, an unknown code and a partial update. Compare manual edits and calendar links before and after cancel, confirm and repeat.
4. Run the narrow parser and app regressions from the [validation guide](../../../docs/validation.md). Record the fixture, expected intervals, observed minutes, warnings, command and result. Distinguish a synthetic example from institution validation.
