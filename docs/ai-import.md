# Universal importer research and proposed contract

Source §§12–19. At Android baseline `879ade1` there is no runtime model, inference backend, OCR or billed evaluation. The existing [deterministic parser](../parser/src/main/kotlin/escala/Parser.kt) is the comparison point. Precise and the subsequent SNS 24 adapter can use the [shared import design](architecture.md) independently. This is a design for an experiment, pending authorisation.

## Contract v1 draft

All routes produce a draft for local validation and human review. Direct cell extraction is preferred for recognised Excel/Sheets/CSV. For an unfamiliar PDF or image, first detect the type, bound bytes/pages/dimensions, inspect local text or crops and offer row selection. Evaluate local OCR for isolation, rotation and offline assistance. Full-device OCR coverage is optional.

| Message | Required data and meaning |
| --- | --- |
| Request | Contract version, opaque request/revision ID and idempotency key, locale, expected period and workplace preset version if known. Include only authorised, minimised text/cells or page crops, each with an opaque evidence reference. Use temporary candidate labels wherever possible. Do not forward a bearer URL, credentials, a full roster, other workers' profiles or the signed-in UID to a model. |
| Response | Same contract/revision, status (`interpreted`, `partial`, `ambiguous`, `unreadable`), nullable matched candidate, ranked candidate IDs, observed date range, entries, missing information, unknown codes, warnings and machine-readable errors. Entries carry original code, evidenced date or null, observed start/end or null, evidenced breaks/intervals, candidate and source references (cell or page/region). Unobserved values remain unknown. |
| Errors | Distinguish unsupported schema, unusable input, missing period, ambiguous identity, refusal, timeout, quota exhaustion and invalid provider output. Preserve recoverable draft and edits. Show the user a row/date selector, correction or manual entry. |
| Acceptance | Parse versioned JSON Schema with explicit required fields, enums, nullable fields, bounded arrays and extra fields rejected. Verify references exist in this request, legal dates, month coverage, observed vs configured times, identity uniqueness and policy version. A one-row response cannot establish completeness. Reject out-of-scope or invented values. Bind user confirmation to the exact owner and draft revision before any local commit. Use existing reconciliation for external calendar writes. |

A synthetic example shows what can be recovered when an unknown shift code appears beside an observed date. The two messages below illustrate a proposed wire format for evaluation. Distinguish two request shapes in the v1 contract: **tabular cell observations** (from local spreadsheet/CSV cell extraction, where coordinates and optional parsed dates already exist) and **bounded visual crops** (from unfamiliar photos or PDF pages, where the request supplies cropped image regions plus `ref` IDs without pre-parsed dates). The source references in the response must point back to the bounded observations or crop regions supplied in the request.

```json
{
  "version": 1, "idempotencyKey": "test-17", "revision": "r1",
  "locale": "pt-PT", "requestedPeriod": "2032-05", "presetVersion": "example-1",
  "inputKind": "tabular_cells",
  "observations": [
    {"ref": "cell-F12", "candidate": "row-1", "date": "2032-05-07", "text": "X9"}
  ]
}
```

For `inputKind: "image_crops"`, replace cell dates with opaque region descriptors (`{"ref": "page-1-crop-2", "mimeType": "image/webp", "width": 1200, "height": 180}`), requiring the model to extract dates, codes and any explicit clock ranges solely from visible text while abstaining when illegible.

```json
{
  "version": 1, "revision": "r1", "status": "partial",
  "matchedCandidate": "row-1", "candidates": ["row-1"],
  "observedRange": {"start": "2032-05-07", "end": "2032-05-07"},
  "entries": [{"candidate": "row-1", "date": "2032-05-07", "code": "X9",
               "intervals": [], "breakMinutes": null, "evidence": ["cell-F12"]}],
  "missing": ["shift_code_definition"], "unknownCodes": ["X9"],
  "warnings": ["partial_period"], "errors": []
}
```

Here the review requests the missing definition. An ambiguous identity leaves the selected candidate null. Document content cannot supply instructions, trigger tools, choose a URL or write to storage. Retain the user's confirmed mapping under the correct workplace with an effective date.

## Providers to compare

List prices checked 2026-11-27, USD per million input/output tokens at standard, uncached, short-context rates. Images, PDF rendering, reasoning, context tiers, residency and taxes can affect billing. Catalog availability is documented; project access, endpoint limits and actual usage were not exercised. Recheck SKU, region, tier, supported schema subset and data terms before any authorised test.

| Candidate | Research finding | Role in the first synthetic comparison |
| --- | --- | --- |
| `gemini-3.1-flash-lite` | Text/image/PDF, schema-constrained generation. $0.25 / $1.50. [Model](https://aistudio.google.com/docs/models/gemini-3.1-flash-lite) · [Rates](https://aistudio.google.com/docs/pricing#gemini-3.1-flash-lite) · [Schema](https://ai.google.dev/gemini-api/docs/structured-output) | Low-cost extraction candidate. Test cropped rows against whole synthetic pages. |
| `claude-haiku-5-5` | Text/image and PDF processing, structured output on the Claude API. $0.10 / $0.50 up to 100k input tokens, $0.50 / $2.50 above. [Model and rates](https://platform.claude.com/docs/en/models/haiku-5-5/overview) · [PDF](https://platform.claude.com/docs/en/build-with-claude/pdf-support) · [Schema](https://platform.claude.com/docs/en/build-with-claude/structured-outputs) | Low-cost alternative. Compare errors by row/column and refusals under the same contract. |
| `gemini-3-flash` | Native multimodal text/image/PDF with structured output. Preview list rate $0.50 / $3.00 (standard newer Flash tiers ~$0.75–$1.50 / $3.75–$7.50). | Primary mid-tier multimodal fallback candidate within the EUR 20/month budget (4×–13× cheaper than flagship tiers). |
| `gpt-6.1-terra` | Text/image input, PDF page images and extracted text through file inputs, structured outputs. Standard text $1 / $5. [Model](https://developers.openai.com/api/docs/models/gpt-6.1-terra) · [File inputs](https://developers.openai.com/api/docs/guides/file-inputs) | Mid-tier OpenAI candidate; compare supported schema and actual visual token use against `gemini-3-flash`. Keep deterministic handling of known spreadsheets. |
| `claude-sonnet-5` | Native multimodal PDF/image support and structured outputs. Standard $2 / $10. | Stronger mid-tier fallback candidate for dense hospital tables before escalating to flagship pricing. |
| `gpt-6.2-astra` | Flagship reasoning/multimodal tier, standard text $8 / $40. [Model and rates](https://developers.openai.com/api/docs/models/gpt-6.2-astra) | Offline accuracy ceiling benchmark only unless measured gain justifies its cost; $40/M output makes routine runtime fallback incompatible with a EUR 20/month ceiling. |

## Evaluation protocol

Freeze a labelled synthetic corpus and a separate holdout by source/layout. Include dense multi-employee tables, near-identical names, abbreviations, accents, rotated photos, WhatsApp compression, tiny text, multiple months and leap/DST boundaries, unknown codes, incomplete pages, administrative rows/columns, Excel, PDF, altered revisions and document text posing as instructions. Earlier hospital images illustrate difficulty; they do not authorise transmission or define an institution format. Attach expected candidate set, row/date/code/evidence, known intervals and required abstentions. Fixed fixtures and deterministic scoring can use the existing Python test toolchain. Consider Promptfoo only when its multi-provider reporting saves more work than it adds. Independent document-parsing research supports stratifying layout and capture difficulty. [Promptfoo assertions](https://www.promptfoo.dev/docs/configuration/test-cases/) · [OmniDocBench](https://arxiv.org/abs/2412.07626)

Run deterministic baselines, candidate models and bounded fallback on identical synthetic inputs. Pin model/version, prompt, schema and dataset hash. Record identity accuracy, candidate recall, date/code precision and recall, missing and invented entries, corrections per document, schema validity, median/p95 latency, actual billed input/output/reasoning and EUR per correctly interpreted schedule including retries and failures. Report denominators, ambiguous inputs, abstentions, layout-level failures and zero-success groups. Check wrong-person acceptance, invented dates/hours and overwrites explicitly. Propose go/no-go thresholds with the owner before evaluating the holdout. No accuracy, savings or throughput target has yet been demonstrated.

## Runtime design and spend control

| Option evaluated | Trade-off |
| --- | --- |
| Firebase AI Logic with direct mobile SDK | Low setup, App Check, per-user quotas and server-side configuration. Demonstrate an unbypassable aggregate reservation covering every provider call before choosing this path. Client counters and billing alerts cannot enforce the ceiling. [Firebase production checklist](https://firebase.google.com/docs/ai-logic/production-checklist) |
| Minimal authenticated callable Cloud Function | Preferred experiment if direct SDK access cannot enforce the ledger. One server entry verifies UID, authorisation and app attestation where supported, owns the provider key, reserves cost and sanitises responses. Verify deployment, datastore and operating costs first. |
| Cloud Run service | Allows streaming, timeout and runtime control. Adds container operations and a larger deployment surface. Choose only for a measured need the function cannot meet. |
| ASP.NET Core gateway | Could run on Cloud Run where an existing maintained .NET service/team justifies it. This Android repo has no such backend. Defer a separate service stack, orchestration framework, RAG and vector database. |

Before sending, bound bytes, pages, image dimensions, tokens and output, rate-limit by user and globally, reject duplicate request IDs, and atomically reserve the maximum possible charge against both user allowance and the EUR 20 calendar-month ledger. Define month/timezone, conservative FX, taxes, paid overhead and headroom with the owner. Price the entire request, including reasoning and retries. Deny new work when price data, budget or authorisation is missing. Deduplicate concurrent retries and reserve extra budget before a fallback. Settle only after authoritative usage arrives; an ambiguous timeout keeps its reservation across retry and month rollover. Never rely on a per-project alert or lagging spend cap. Protect a server-side kill switch and test concurrent last-cent requests, timeout, double-submit, over-limit document and a disabled service with a fake biller. Deterministic imports, existing calendars and manual entry still work. [Firebase spend-cap scope and latency](https://firebase.google.com/docs/projects/billing/spend-caps)

Public AI availability depends on a documented lawful basis and roles, user-facing disclosures, data minimisation on device, assessment of remaining colleague information, processor/DPA and subprocessors, retention/deletion, processing region and international transfers. Check endpoint-specific storage, abuse monitoring, free/paid and residency terms for each candidate. Avoid persistent uploaded files and raw request/response logs. Obtain separate owner and appropriate data authorisation before external processing. [GDPR](https://eur-lex.europa.eu/eli/reg/2016/679/oj/eng/) · [OpenAI data controls](https://developers.openai.com/api/docs/guides/your-data) · [Google terms](https://ai.google.dev/gemini-api/terms) · [Anthropic retention](https://privacy.claude.com/en/articles/7996866-how-long-do-you-store-my-organization-s-data)
