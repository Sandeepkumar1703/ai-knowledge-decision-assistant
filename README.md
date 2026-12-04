# AI Knowledge & Decision Assistant

A multi-tenant knowledge assistant built with Java 21, Spring Boot 3, H2/PostgreSQL, PDFBox, deterministic local retrieval, optional Anthropic answer generation, and a plain HTML/JavaScript frontend.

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

Open `http://localhost:8080`. Set `ANTHROPIC_API_KEY` to enable Claude; without it the app uses extractive mode.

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

Registration creates an organization, a BCrypt-hashed user, and an opaque assistant token. Admin requests get their organization from the signed JWT. Public `/api/ask` requests resolve the submitted assistant token to an organization in the database; the client cannot submit an organization ID. PDF text is split into page-bounded chunks and persisted in `knowledge_chunks`, tagged with org, document, filename, and page. On startup, the service rebuilds a separate in-memory retrieval index per organization from those rows. The database also stores organization, user, assistant, document metadata, and usage events; uploaded PDF bytes are stored below `uploads/{orgId}/`.

### API flow

The browser registers or logs in, stores the returned admin JWT, and uses it for the organization dashboard, document management, assistant token management, and usage endpoints. The visitor iframe loads `/a/{token}` without login and posts `{token, question}` to `/api/ask`. The server validates the token, derives the tenant, retrieves only that tenant's chunks, answers, and returns references in filename/page metadata. Admin JWTs are deliberately rejected by `/api/ask`.

## Knowledge Processing

PDFBox extracts text page by page. Text is chunked to approximately 500 words with 80-word overlap, never crossing page boundaries. Chunks persist in the database and startup rebuilds each org's in-memory index. Retrieval requires exact overlap on at least one meaningful token (after removing common stop words), then combines token-overlap and vector ranks with RRF. This is not Lucene BM25.

The default `EMBEDDINGS_MODE=hashed` is a deterministic 128-dimension hashed lexical vector, **not a semantic embedding model**. It is fast and local but has hash collisions and token-level similarity. Set `EMBEDDINGS_MODE=all-minilm-l6-v2` to use the packaged LangChain4j all-MiniLM-L6-v2 ONNX embedding model; model initialization is local and can increase startup/query latency. Both modes use persisted text chunks and rebuild their in-memory vectors at startup.

## AI Responsibilities

| Component | Responsibility |
|---|---|
| `QuestionClassifier` | Heuristically labels questions as direct, policy, procedural, multi-condition, comparison, or out-of-scope |
| `PolicyRuleExtractor` | Extracts source-checked policy rules from retrieved chunks; falls back to deterministic threshold/exclusion patterns |
| `DecompositionService` | Requests validated JSON facts/decision kinds from the LLM; uses regex extraction if unavailable or invalid |
| LLM | Generate the final natural-language answer from retrieved context and (for decisions) the structured result |
| `BooleanDecision` | Deterministically evaluates numeric, string, Boolean, and `IN` policy rules against facts |
| `ScoreDecision` | Measures the fraction of selected-document rules directly supported by cited retrieved text |
| `ChoiceDecision` | Selects the top-scoring policy document and retains rules from every document within 0.05 of its retrieval score |
| `AskPipeline` | Runs decision components in parallel, combines their results, and chooses ELIGIBLE/NOT_ELIGIBLE/NEEDS_REVIEW |
| Citation verifier | Strip citations not backed by retrieved chunks |

`BooleanDecision`, `ScoreDecision`, and `ChoiceDecision` are **System 1**: deterministic application code that makes no LLM calls. LLM output is not allowed to choose the verdict. The `DecompositionService` validates the LLM JSON shape and value types; absent keys, failed calls, or invalid JSON switch to `REGEX_FALLBACK`. `PolicyRuleExtractor` validates rule fields and source pages against retrieved chunks before a rule can be evaluated.

## Why this split

- The LLM interprets the question into typed facts and extracts policy rules; deterministic code evaluates those facts/rules so the verdict is inspectable and repeatable.
- Rule results retain their source document and page. The category/document choice scopes the rule set used for combination.
- The LLM writes an explanation but cannot override the application-combined result; citations are checked against retrieved chunks.
- With no API key, deterministic regex decomposition/rule extraction and extractive answer mode keep the pipeline usable and report their fallback status.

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
- Document queries require `org_id` plus document ID.
- PDF files are stored under `uploads/{orgId}/{docId}.pdf` and have no public static route.
- Regeneration replaces the token immediately.
- `JWT_SECRET` must be set to a strong private value outside development; the built-in fallback is only for local demos. Never deploy with the fallback.

## API

- `POST /api/auth/register`
- `POST /api/auth/login`
- `GET /api/org/me`
- `GET /api/documents`
- `GET /api/documents/{documentId}`
- `POST /api/documents`
- `DELETE /api/documents/{documentId}`
- `GET /api/assistant`
- `POST /api/assistant/regenerate`
- `GET /api/assistant/embed-code`
- `GET /api/usage`
- `POST /api/ask`
- `GET /a/{token}`
- `GET /external_page.html`

## Database schema and setup

Hibernate creates/updates the relational schema from the JPA entities at startup (`spring.jpa.hibernate.ddl-auto: update`). The principal tables/entities are `Organization`, `UserAccount`, `Assistant`, `Document`, `KnowledgeChunk`, and `UsageEvent`; documents, chunks, and usage events are tenant-associated by `org_id`. Development defaults to file-backed H2 at `./data/assistant`. Set `DATABASE_URL`, `DATABASE_USERNAME`, and `DATABASE_PASSWORD` to use PostgreSQL. There are no migration scripts yet; production deployments should add versioned migrations.

## Embed code

The dashboard returns this iframe pattern:

```html
<iframe
  src="http://localhost:8080/a/ASSISTANT_TOKEN"
  width="380"
  height="620"
  title="AI Assistant">
</iframe>
```

The dashboard creates an iframe URL using the current deployment origin and provides a copy button. Replace `ASSISTANT_TOKEN` with the token obtained from `/api/assistant`. For the script form, `/embed.js` reads the `data-token` attribute and creates the iframe. The external-page demo accepts an `assistantOrigin` query parameter; for example, use `?token=ASSISTANT_TOKEN&assistantOrigin=https%3A%2F%2Fassistant.example.com` when the assistant is deployed at `https://assistant.example.com`. Its source defaults to `http://localhost:8080` for local demos.

## Mandatory Limits

- 10 PDFs per organization
- 20 pages per PDF
- 10 MB per PDF
- PDF-only, no encrypted PDFs, and no scanned/empty-text PDFs

## Error handling

| Case | HTTP status | User-facing message |
|---|---:|---|
| Empty question | 400 | Question cannot be empty |
| Question over 2000 characters | 400 | Question is limited to 2000 characters |
| Invalid/inactive assistant token | 401 | Invalid or inactive assistant token |
| Admin JWT on `/api/ask` | 401 | Admin JWT is not accepted on the public ask endpoint |
| Non-PDF upload | 400 | Only PDF files are accepted |
| PDF over 10 MB | 413 | PDF exceeds the 10 MB size limit |
| More than 10 PDFs | 400 | Maximum of 10 PDFs reached |
| PDF over 20 pages | 400 | PDF exceeds the 20 page limit |
| Corrupt PDF | 422 | Invalid or corrupt PDF |
| Encrypted PDF | 400 | Password-protected PDFs are not supported |
| Scanned/empty-text PDF | 422 | Scanned or empty-text PDFs are not supported |
| Document from another org | 404 | Document not found |
| No relevant knowledge | 200 | The knowledge base does not contain information to answer this. |
| LLM/API failure | 200 | Extractive fallback; `extractiveFallback=true` and the chat displays a notice |
| Invalid LLM decomposition/rules JSON | 200 | Validated output is rejected; regex extraction is used and marked `REGEX_FALLBACK` |
| Decision failure or timeout | 200 | `NEEDS_REVIEW`, friendly human-review message, and usage event recorded |

## Sample data and test questions

`sample_data/northfield/` contains 3 Northfield PDFs: `Scholarship_Rules.pdf`, `Admissions_Guidelines.pdf`, and `Student_Handbook.pdf`. `sample_data/careplus/` contains 3 CarePlus PDFs: `Leave_Policy.pdf`, `Claims_Procedure.pdf`, and `Benefits_Overview.pdf`. Together those are 6 organization-specific PDFs; there is one additional generic demo PDF in `sample_data/demo/`. `sample_data/test_questions.json` contains 20 questions total (10 per organization), including 2 labeled multi-condition, 2 comparison, and 2 out-of-scope questions.

The Northfield multi-condition example is “I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?” and exercises multiple structured decisions when relevant Northfield content has been indexed. A comparison question uses structured decisions only when retrieved policy rules and at least one matching question fact are present; otherwise it gets the normal grounded answer. The campus-mascot and Northfield-mascot questions are out of scope and should produce unable-to-answer responses.

## Additional Demo Resources

This repository also includes supplementary resources to help developers, testers, and reviewers understand and evaluate KnowlyAI.

### 1. API Testing Guide

**File:** `docs/KnowlyAI_API_Testing_Guide.pdf`

The API Testing Guide provides practical instructions for testing the application's endpoints and validating its functionality.

It covers:

- Organization registration and login
- JWT authentication
- Organization profile and details
- PDF document upload and deletion
- Assistant token generation and regeneration
- Public question-answering API
- Usage tracking API
- Multi-tenant security and organization isolation
- API testing commands
- End-to-end testing checklist

### 2. Sample Knowledge Base PDF

**File:** `sample_data/demo/Northfield_University_Sample_Knowledge_Base.pdf`

This is a fictional university policy document provided for demonstration and testing purposes.

It contains:

- Merit scholarship eligibility criteria
- Sports scholarship eligibility criteria
- GPA and academic-year requirements
- Scholarship application procedures
- Student support information
- Frequently asked questions

### 3. How to Run the Demo

Follow these steps to test the sample knowledge base:

1. Clone this repository.
2. Start the application using the setup instructions above.
3. Open `http://localhost:8080` in your browser.
4. Register a new organization or sign in.
5. Navigate to the **Knowledge Base** section.
6. Upload `Northfield_University_Sample_Knowledge_Base.pdf`.
7. Wait for the document processing and indexing to complete.
8. Navigate to the **Assistant** section.
9. Generate or retrieve your assistant URL.
10. Open the public assistant page.
11. Ask questions based on the uploaded university policy document.

### 4. What Reviewers Can Test

The sample knowledge base can be used to evaluate:

- PDF upload and text extraction
- Knowledge-base indexing and retrieval
- Direct factual questions
- Policy-related questions
- Procedural questions
- Boolean decision components
- Score-based decision components
- Choice-based decision components
- `ELIGIBLE`, `NOT_ELIGIBLE`, and `NEEDS_REVIEW` outcomes
- Document citations and page references
- Out-of-scope question handling

### 5. Important Notes

- The sample university, policies, scholarship rules, and eligibility criteria are fictional.
- These resources are intended exclusively for software testing and demonstration.
- They must not be treated as real university regulations.
- Each organization's uploaded documents must remain isolated from other organizations.
- The API Testing Guide is included to help developers and reviewers reproduce the application's functionality.

## Tests

`mvn test` runs the JUnit 5 and MockMvc suites. The Phase 1 suite covers registration/login, organization/assistant retrieval, admin-token/assistant-token separation, and regeneration. `IsolationTests` verifies that retrieval metadata always belongs to the requested `orgId` and that an org cannot receive chunks for another org.

Run the cross-tenant check directly with:

```powershell
mvn test -Dtest=IsolationTests
```

The same suite also demonstrates the required `orgId` guard: `retrieve(null, question, topK)` is rejected instead of silently falling back to a default tenant.

## Known Limitations

- H2 is the development database; PostgreSQL is supported via environment variables.
- OCR is not implemented.
- The in-memory vectors are rebuilt from persisted `KnowledgeChunk` rows at startup; uploaded PDFs do not need to be reprocessed after ordinary restarts.
- In local runs, H2 and uploaded PDFs are stored on disk. Docker Compose persists H2 in a named volume and uploads in `./uploads`; removing those volumes/files loses those persisted records and bytes.
- Regex fallback supports common numeric thresholds, year ranges, leave entitlements, and selected exclusions; broader policy-language coverage should be tested before production.
- Async ingestion, rate limiting, refresh tokens, and observability should be added before production.
