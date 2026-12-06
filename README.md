# AI Knowledge & Decision Assistant

A multi-tenant knowledge assistant built with Java 21, Spring Boot 3, H2/PostgreSQL, PDFBox, and a plain HTML/JavaScript frontend. Retrieval combines all-MiniLM embeddings with lexical overlap using reciprocal-rank fusion (RRF), with hashed embeddings as a fallback; answers can optionally use Anthropic.

## Prerequisites

- Java 21
- Maven 3.9+
- Docker Desktop (optional)
- Anthropic API key (optional)

## Local Setup

If Java 21 and Maven are not yet on `PATH`, set Java explicitly:

```powershell
$env:JAVA_HOME="C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot"
$env:Path="$env:JAVA_HOME\bin;$env:Path"
& C:\tools\apache-maven-3.9.9\bin\mvn.cmd spring-boot:run
```

The `C:\tools\apache-maven-3.9.9` path is machine-specific. If Java 21 and Maven are on `PATH`, run simply:

```powershell
mvn spring-boot:run
```

Open `http://localhost:8080`. `ANTHROPIC_API_KEY` is optional.

### macOS and Linux

On macOS, select an installed Java 21 JDK and start the application:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
mvn spring-boot:run
```

On Linux, set `JAVA_HOME` to the installed Java 21 JDK:

```bash
export JAVA_HOME=/path/to/jdk-21
export PATH="$JAVA_HOME/bin:$PATH"
mvn spring-boot:run
```

### Running without an LLM key

The app runs without `ANTHROPIC_API_KEY`. For decision questions, regex patterns extract facts from the question and policy rules from retrieved passages; the response reports `decomposition.source: REGEX_FALLBACK`. Answers use short extractive passages with file and page citations, and the chat indicates that the LLM is unavailable.

The Boolean, Choice, and Score components evaluate their inputs deterministically, and application logic combines those results into the verdict. The LLM does not generate or override the verdict. When an LLM is enabled, it can supply the extracted facts and rules, so different extraction results may affect the decision inputs and outcome.

The LLM path for question decomposition, policy-rule extraction, and natural-language answers is implemented behind `LlmClient` and tested with a stubbed client. Set `ANTHROPIC_API_KEY` in the environment (see `.env.example`) and restart the app to enable it. Decision responses then report `decomposition.source: LLM`; direct-answer responses do not include a decomposition. Regex and LLM extraction can differ on unusual phrasing, so review decisions that depend on those facts.

## Environment

Spring reads environment variables directly; no dotenv library or separate environment-file loader is required. Set variables in PowerShell before starting the app:

```powershell
$env:DATABASE_URL="jdbc:postgresql://localhost:5432/assistant"
$env:DATABASE_USERNAME="assistant"
$env:DATABASE_PASSWORD="change-me"
$env:JWT_SECRET="a-long-random-secret"
$env:ANTHROPIC_API_KEY=""
```

`.env.example` documents the available settings. Docker Compose can also read matching shell variables. For local H2 development, only `JWT_SECRET` and optionally `ANTHROPIC_API_KEY` need to be set.

| Variable | Default | Purpose |
|---|---|---|
| `EMBEDDINGS_MODE` | `langchain4j` | Selects MiniLM embeddings; initialization failures fall back to `hashed`. |
| `CONFIDENCE_THRESHOLD` | `0.75` | Minimum salient-term coverage **or** embedding cosine similarity required to accept a retrieved chunk. |
| `DECISION_TIMEOUT_MS` | `3000` | Maximum time allowed for structured decision checks. |

## Docker

```powershell
docker compose up --build
```

Open `http://localhost:8080` after the application starts.

## Architecture

```mermaid
flowchart LR
  V[Visitor] -->|token + question| API["/api/ask"]
  API --> ORG[Resolve active assistant token to org]
  ORG --> RET[Retrieve chunks for that org only]
  RET --> CLS[Rule-based question classifier]
  CLS --> DEC{Decision path?}
  DEC -->|Yes| RULES[Extract policy rules]
  RULES --> DECOMP[LLM decomposition or regex fallback]
  DECOMP --> CHOICE[Choose applicable policy document]
  CHOICE --> SYS[Parallel Boolean rule checks and score]
  SYS --> APP[Application combines verdict]
  APP --> LLM1[LLM writes grounded explanation]
  DEC -->|No| LLM2[LLM writes grounded answer]
  LLM1 --> CIT[Citation verifier]
  LLM2 --> CIT
  CIT --> USAGE[Usage event]
```

### Data flow

Registration creates an organization, a BCrypt-hashed user, and an opaque assistant token. Admin requests get their organization from the signed JWT. Public `/api/ask` requests resolve the submitted assistant token to an organization in the database; the client cannot submit an organization ID. PDF text is split into page-bounded chunks and persisted in `knowledge_chunks`, tagged with org, document, filename, and page. On startup, the service rebuilds a separate in-memory retrieval index per organization from those rows. JPA creates/updates the relational schema automatically from the entities. The main tables are `organizations`, `users`, `assistants`, `documents`, `knowledge_chunks`, and `usage_events`. Uploaded PDF bytes are stored below `uploads/{orgId}/`.

### API flow

The browser registers or logs in, stores the returned admin JWT, and uses it for the organization dashboard, document management, assistant token management, and usage endpoints. The visitor iframe loads `/a/{token}` without login and posts `{token, question}` to `/api/ask`. The server validates the token, derives the tenant, retrieves only that tenant's chunks, answers, and returns references in filename/page metadata. Admin JWTs are deliberately rejected by `/api/ask`.

## Knowledge Processing

PDFBox extracts text page by page. Text is chunked to approximately 500 words with 80-word overlap, never crossing page boundaries. Chunks persist in the database and startup rebuilds each org's in-memory index. Retrieval ranks chunks with lexical overlap and embedding similarity using reciprocal-rank fusion (RRF). Relevance is measured over salient question terms after removing stopwords, question words, and generic applicant/year filler; a chunk is accepted when either its salient-term coverage or embedding cosine similarity reaches the default `CONFIDENCE_THRESHOLD=0.75`. This also allows a strong embedding match without lexical overlap, while unrelated and cross-organization questions still receive the not-in-the-knowledge-base response.

The default `EMBEDDINGS_MODE=langchain4j` loads the local all-MiniLM-L6-v2 ONNX model through LangChain4j. Startup validates the model before indexing. If model initialization or validation fails, the application logs the error and falls back to `hashed` embeddings so it can still start. Set `EMBEDDINGS_MODE=hashed` to select that mode explicitly; it uses a deterministic 128-dimension hashed lexical vector, **not a semantic embedding model**, and can have hash collisions. Both modes use persisted text chunks and rebuild their in-memory vectors at startup.

## AI Responsibilities

| Component | Responsibility |
|---|---|
| `QuestionClassifier` | Heuristically labels questions as direct, policy, procedural, multi-condition, or comparison; unmatched questions default to direct |
| `PolicyRuleExtractor` | Extracts source-checked policy rules from retrieved chunks; falls back to deterministic threshold/exclusion patterns |
| `DecompositionService` | Requests validated JSON facts/decision kinds from the LLM; uses regex extraction if unavailable or invalid |
| LLM | Generate the final natural-language answer from retrieved context and (for decisions) the structured result |
| `BooleanDecision` | Deterministically evaluates numeric, string, Boolean, and `IN` policy rules against facts |
| `ScoreDecision` | Measures the fraction of selected-document rules directly supported by retrieved policy text |
| `ChoiceDecision` | Selects the top-scoring policy document and retains rules from every document within 0.05 of its retrieval score |
| `AskPipeline` | Runs decision components in parallel, combines their results, and chooses ELIGIBLE/NOT_ELIGIBLE/NEEDS_REVIEW |
| Citation verifier | Strip citations not backed by retrieved chunks |

### System 1 decisions

System 1 decisions in this project are structured, deterministic decisions performed by `BooleanDecision`, `ScoreDecision`, and `ChoiceDecision`; they do not call the LLM. Numeric comparisons such as `gpa >= 8.0` are code because they should be repeatable, testable, and inspectable rather than generated as prose. The application validates extracted policy rules and facts before evaluating them.

The `Decision<T>` interface is the extension point: any component that returns a typed decision (boolean, choice, or score) with confidence may implement it, including a trained System 1 model such as Laya. The current implementations are deterministic, rule-based System 1 decisions.

Confidence meanings:

- Boolean: `1.0` means the supplied fact was definitely evaluated and passed or failed the rule; `0.0` means the fact was missing or could not be evaluated. This is a deterministic evaluation status, not a probability that the policy is correct.
- Choice: normalized score margin `(top document score - second document score) / top document score`, bounded to `[0, 1]`; `1.0` means there was only one candidate document, while `0.0` means a tie or no positive top score.
- Score: the fraction of applicable policy rules directly supported by retrieved policy text; its confidence equals that support fraction.

## Why this split

- **LLM for language:** when available, it proposes typed facts/rules and writes a natural-language explanation grounded in retrieved context.
- **System 1 for structured decisions:** deterministic Boolean, Choice, and Score components evaluate validated facts and policy rules.
- **Application logic for combination:** the pipeline applies verdict precedence, handles missing facts and failures, and chooses `ELIGIBLE`, `NOT_ELIGIBLE`, or `NEEDS_REVIEW`. The LLM cannot override that verdict.
- Rule results retain source document/page information; citations are checked against retrieved chunks.
- Without an API key, regex extraction and extractive answers keep the pipeline usable. Regex coverage depends on the phrasing described in Known Limitations.

### Parallelism

`AskPipeline.decisionPath` selects the top-scoring policy document and keeps rules from every rule-bearing document whose retrieval score is no more than 0.05 below that top score. Thus closely ranked documents covering the same question can jointly determine the result; lower-ranked documents are excluded. It runs each Boolean evaluation and the policy-text support score on a dedicated four-thread executor, waiting with configurable `DECISION_TIMEOUT_MS` (default 3000 ms). Extraction, decomposition, task failure, or timeout returns `NEEDS_REVIEW`, records a human-review usage event, and shows a friendly message instead of returning a server error.

Comparison questions use this decision path only when retrieved policy rules and at least one fact matching a selected rule are available; otherwise they use the grounded-answer path. Sports-scholarship negations such as “I do not have a sports scholarship” and “no sports scholarship” are treated as the Boolean fact `false`: the exclusion does not trigger, so satisfying all other rules yields `ELIGIBLE`. If the question omits whether the applicant has a sports scholarship, that required fact is missing and the verdict is `NEEDS_REVIEW`.

Each decision response includes a `rule` label explaining the tested condition. Exclusion labels explicitly state that a matching exclusion triggers `NOT_ELIGIBLE`. The generated explanation is checked against the deterministic verdict; a contradiction is replaced with the application-generated decision explanation.

### Decision-flow example

Question: “I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?”

```json
{
  "questionType": "MULTI_CONDITION_DECISION",
  "facts": [
    {"name": "gpa", "value": 8.2, "type": "NUMBER"},
    {"name": "year", "value": 2, "type": "NUMBER"},
    {"name": "sports_scholarship", "value": true, "type": "BOOLEAN"}
  ],
  "decisionsNeeded": ["BOOLEAN", "CHOICE", "SCORE"],
  "missingFacts": [],
  "source": "REGEX_FALLBACK"
}
```

The corresponding fallback rules include `gpa >= 8.0` and the year range as separate `year >= 1` and `year <= 4` requirements, plus `sports_scholarship == true` as an exclusion. The triggered exclusion yields `NOT_ELIGIBLE`; each evaluated rule returns its source filename/page.

## Security and Isolation

- Admin JWT claims contain `org_id`; request bodies and queries never supply tenant identity.
- Assistant tokens are cryptographically random opaque IDs resolved to `org_id` server-side.
- Admin JWTs are rejected at `/api/ask`; assistant tokens cannot access `/api/**` admin routes.
- HTTP Basic and form login are disabled; the JWT filter is the only admin authentication mechanism.
- Document queries require `org_id` plus document ID.
- PDF files are stored under `uploads/{orgId}/{docId}.pdf` and have no public static route.
- Regeneration replaces the token immediately.
- `JWT_SECRET` must be set to a strong private value outside development; the built-in fallback is only for local demos. Never deploy with the fallback.

## API

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register an organization and admin account. |
| `POST` | `/api/auth/login` | Public | Authenticate an admin account. |
| `GET` | `/api/org/me` | Admin JWT | Get the authenticated organization's profile. |
| `GET` | `/api/documents` | Admin JWT | List the organization's documents. |
| `GET` | `/api/documents/{documentId}` | Admin JWT | Get one organization-owned document. |
| `POST` | `/api/documents` | Admin JWT | Upload and process a PDF. |
| `DELETE` | `/api/documents/{documentId}` | Admin JWT | Delete one organization-owned document. |
| `GET` | `/api/assistant` | Admin JWT | Get assistant settings and its public token. |
| `POST` | `/api/assistant/regenerate` | Admin JWT | Regenerate the public assistant token. |
| `GET` | `/api/assistant/embed-code` | Admin JWT | Get `iframe` and `script` embed snippets. |
| `GET` | `/api/usage` | Admin JWT | Get organization usage counts. |
| `POST` | `/api/ask` | Assistant token in request body | Ask a public assistant a question. |
| `GET` | `/a/{token}` | Public assistant token in URL | Load the public chat page. |
| `GET` | `/external_page.html` | Public | Load the external-page embed demo. |

## Database schema and setup

JPA entities create/update the schema automatically at startup (`spring.jpa.hibernate.ddl-auto: update`). The main tables are `organizations`, `users`, `assistants`, `documents`, `knowledge_chunks`, and `usage_events`; tenant-owned records carry `org_id`. Development defaults to file-backed H2 at `./data/assistant`. Set `DATABASE_URL`, `DATABASE_USERNAME`, and `DATABASE_PASSWORD` to use PostgreSQL. There are no migration scripts yet; production deployments should add versioned migrations.

## Embed code

The dashboard and `GET /api/assistant/embed-code` use one shared generator and offer two responsive iframe variants (the endpoint substitutes the deployment origin and token). **Chat widget** keeps a compact embedded panel at up to 480px wide:

```html
<iframe src="http://localhost:8080/a/ASSISTANT_TOKEN" title="AI Assistant" style="border:0;width:100%;max-width:480px;height:min(600px,80vh);min-height:360px;"></iframe>
```

**Full width** fills its containing element for an inline assistant panel:

```html
<iframe src="http://localhost:8080/a/ASSISTANT_TOKEN" title="AI Assistant" style="border:0;width:100%;height:min(700px,85vh);min-height:360px;"></iframe>
```

The endpoint retains the `iframe` and `script` response fields for the Chat widget and also returns `fullWidthIframe` and `fullWidthScript`. Each generated script encodes the same iframe markup exposed by its corresponding iframe field in `data-iframe`; `/embed.js` decodes and inserts either layout. The external-page demo is [`src/main/resources/static/external_page.html`](src/main/resources/static/external_page.html); it accepts `?token=ASSISTANT_TOKEN&assistantOrigin=https%3A%2F%2Fassistant.example.com` for a deployed assistant and defaults to `http://localhost:8080` for local demos.

### Visitor chat responsive check

Open `/responsive_test.html?token=ASSISTANT_TOKEN` to inspect the assistant in fixed 280×420, 320×480, 380×560, and 480×600 iframes, a 100%-width × 70vh iframe, and a 768px-wide container. For a direct viewport check, open `/a/ASSISTANT_TOKEN` in browser responsive design mode at 280×420, 320×480, 380×560, 480×600, 768×900, and 1280×800. At each size run this in the page console; the result must report `pass: true`:

```js
(() => {
  const send = document.querySelector('#send').getBoundingClientRect();
  const textarea = document.querySelector('#question').getBoundingClientRect();
  const width = document.documentElement.clientWidth;
  const height = document.documentElement.clientHeight;
  const inside = rect => rect.left >= 0 && rect.right <= width && rect.top >= 0 && rect.bottom <= height;
  return {
    scrollWidth: document.documentElement.scrollWidth,
    clientWidth: width,
    sendInside: inside(send),
    textareaInside: inside(textarea),
    pass: document.documentElement.scrollWidth <= width && inside(send) && inside(textarea)
  };
})();
```

## Mandatory Limits

- 10 PDFs per organization
- 20 pages per PDF
- 10 MB per PDF
- PDF-only, no encrypted PDFs, and no scanned/empty-text PDFs

## Error handling

Core API/decision cases:

| Case | HTTP/result | Message or visible behavior |
|---|---:|---|
| Missing or Basic credentials on a protected admin API | 401 | `Authentication required` |
| Invalid/expired admin JWT, or assistant token used as admin Bearer token | 401 | `Invalid or expired admin token` |
| Admin JWT on `/api/ask` | 401 | `Admin JWT is not accepted on the public ask endpoint` |
| Invalid/inactive assistant token on `/api/ask` | 401 | `Invalid or inactive assistant token` |
| No relevant knowledge retrieved | 200 | `The knowledge base does not contain information to answer this.` |
| Required fact missing | 200, `NEEDS_REVIEW` | Names the missing fact(s), e.g. `I could not find your sports scholarship status. Please include it.` |
| Unsupported policy rule or no supported rule set | 200, `NEEDS_REVIEW` | `Some required facts or policy checks could not be completed safely. Decision: NEEDS_REVIEW.` |
| Decision evaluation failure or timeout | 200, `NEEDS_REVIEW` | `I couldn't complete the policy checks safely. Please contact a human reviewer.` |

Other validated request and upload cases:

| Case | HTTP status | Message |
|---|---:|---|
| Empty question / question over 2000 characters | 400 | `Question cannot be empty` / `Question is limited to 2000 characters` |
| Non-PDF / over 10 MB / more than 10 PDFs / over 20 pages | 400 / 413 / 400 / 400 | `Only PDF files are accepted` / `PDF exceeds the 10 MB size limit` / `Maximum of 10 PDFs reached` / `PDF exceeds the 20 page limit` |
| Corrupt, encrypted, or scanned/empty-text PDF | 422 / 400 / 422 | `Invalid or corrupt PDF` / `Password-protected PDFs are not supported` / `Scanned or empty-text PDFs are not supported` |
| PDF processing fails after upload begins | 422 | `Invalid or corrupt PDF`; failed records include a failure reason and the stored file/index content is cleaned up |
| Document belongs to another organization | 404 | `Document not found` |
| LLM unavailable or answer generation fails | 200 | Extractive answer with an extractive-fallback notice |
| Invalid LLM extraction JSON | 200 | Rejected; regex fallback is used and marked `REGEX_FALLBACK` |

## Sample data and test questions

The test dataset uses:

- `sample_data/greenfield/`: `Fee_Structure.pdf`, `Hostel_Rules.pdf`, and `Scholarship_Rules.pdf`.
- `sample_data/metrocare/`: `Claims_Procedure.pdf`, `Leave_Policy.pdf`, and `Visitor_Policy.pdf`.
- `sample_data/demo/Northfield_University_Sample_Knowledge_Base.pdf` remains available for the separate demo.

`sample_data/test_questions.json` contains 28 questions: QA1–QA16 for Greenfield College and QB1–QB12 for Metro Care Hospital. `SampleQuestionsTests` uploads the six organization PDFs and runs all 28 questions.

- Multi-condition questions: QA7–QA12 and QB7–QB9.
- Questions expected to require multiple structured decision checks: QA7–QA12 exercise the scholarship eligibility path (Boolean, Choice, and Score); QB7–QB9 check the separate service-years and performance-rating rules for Extended Leave. QA12 is expected to return `NEEDS_REVIEW` because the sports-scholarship fact is missing.
- Out of scope: QA13–QA14 and QB10.
- Isolation: QA15–QA16 ask for Metro Care information from Greenfield; QB11–QB12 ask for Greenfield information from Metro Care. The JSON uses the existing `out_of_scope` type for these isolation cases too.

The out-of-scope and isolation questions should receive the no-relevant-knowledge response without references. The TEST_CASES guide notes that QB7–QB9 can expose gaps in rule extraction; any mismatch should be reported as a finding rather than changing the expected result.

## API Testing Guide

The optional API testing guide is available at [docs/KnowlyAI_API_Testing_Guide.pdf](docs/KnowlyAI_API_Testing_Guide.pdf).

## Production improvements

- Add versioned database migrations and a production database backup/restore procedure.
- Replace the in-memory retrieval index with durable vector/index storage and define reindexing behavior.
- Add asynchronous document ingestion, retries, and operational status reporting for larger workloads.
- Add OCR for scanned PDFs, with explicit confidence and review handling.
- Add API rate limits, structured metrics, tracing, and security/audit monitoring.
- Store secrets in a managed secret store and enforce a deployment-specific JWT secret.

## Tests

`mvn test` runs the JUnit 5 and MockMvc tests covering authentication and public-route rules, tenant isolation for usage/documents/assistant settings/retrieval, upload limits and PDF processing, deterministic decisions and extraction fallbacks, embedding initialization and hashed fallback, all 28 sample questions with LangChain4j, references/answer fallback, embed-code consistency, and persisted retrieval/chunk deletion.

Run the cross-tenant check directly with:

```powershell
mvn test -Dtest=IsolationTests
```

The same suite also demonstrates the required `orgId` guard: `retrieve(null, question, topK)` is rejected instead of silently falling back to a default tenant.

## Known Limitations

- OCR is not implemented; PDFs need extractable text.
- LangChain4j all-MiniLM-L6-v2 embeddings are the default and may increase startup time; if loading fails, hashed vectors are used. Hashed vectors provide lexical, not semantic, similarity.
- Regex fact and rule fallbacks depend on phrasing and cover only supported patterns; other policy language should result in review, not be treated as evaluated.
- Admin JWTs are stored in browser `localStorage`.
- The development JWT secret fallback in `application.yml` must be replaced with a strong private `JWT_SECRET` before deployment.
- The opaque assistant token is part of the public URL path.
- There is no rate limiting.
- Uploaded document text is untrusted and may contain prompt injection; prompt constraints and citation checks do not eliminate that risk.
- The in-memory index is rebuilt from persisted `KnowledgeChunk` rows at startup. H2 and uploaded PDFs are stored on disk locally; removing Docker volumes or files loses the corresponding data.
- There are no database migration scripts yet; production deployments should add versioned migrations.
