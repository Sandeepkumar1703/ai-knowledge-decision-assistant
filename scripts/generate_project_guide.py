from pathlib import Path
from docx import Document
from docx.shared import Inches, Pt
from docx.enum.text import WD_ALIGN_PARAGRAPH

root = Path(__file__).resolve().parents[1]
out = root / "Project_Guide.docx"

doc = Document()
styles = doc.styles
styles["Normal"].font.name = "Aptos"
styles["Normal"].font.size = Pt(10)

for name, size, color in [("Title", 22, "173A2B"), ("Heading 1", 16, "176B48"), ("Heading 2", 12, "18201C")]:
    style = styles[name]
    style.font.name = "Aptos Display"
    style.font.size = Pt(size)
    style.font.color.rgb = __import__("docx").shared.RGBColor.from_string(color)

p = doc.add_paragraph()
p.style = "Title"
p.alignment = WD_ALIGN_PARAGRAPH.CENTER
p.add_run("AI Knowledge & Decision Assistant")
p = doc.add_paragraph()
p.alignment = WD_ALIGN_PARAGRAPH.CENTER
p.add_run("Project Setup, Commands, Login, Architecture, Application Flow and Demo Guide").italic = True

doc.add_heading("1. Project Overview", level=1)
doc.add_paragraph(
    "This is a multi-tenant Java 21 and Spring Boot 3 application that lets organizations upload PDF knowledge bases, "
    "generate public assistant URLs, embed a visitor chat, retrieve grounded answers, and use structured System 1 decisions for eligibility-style questions."
)

doc.add_heading("2. Technology Stack", level=1)
for text in [
    "Frontend: plain HTML, CSS and JavaScript",
    "Backend: Java 21, Spring Boot 3.3.6, Spring MVC, Spring Security",
    "Database: H2 for development, PostgreSQL-ready through environment variables",
    "Build: Apache Maven",
    "PDF processing: Apache PDFBox",
    "Retrieval: Apache Lucene BM25 plus deterministic vector tie-breaker and Reciprocal Rank Fusion",
    "Embeddings: LangChain4j all-MiniLM-L6-v2 dependency; deterministic mode is used for repeatable demos",
    "LLM: Anthropic Claude adapter with extractive fallback",
    "Structured decisions: Boolean, Score and Choice System 1 components",
    "Testing: JUnit 5, Spring Boot Test and MockMvc",
    "Hosting: Docker/Docker Compose",
]:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("3. Prerequisites", level=1)
for text in ["Java 21", "Apache Maven 3.9 or newer", "Windows PowerShell", "Docker Desktop, optional", "Anthropic API key, optional"]:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("4. Workspace and Setup Commands", level=1)
doc.add_paragraph("Open the project folder:")
doc.add_paragraph('cd "C:\\Users\\Ranjay Kumar\\OneDrive\\Desktop\\ai-knowledge-decision-assistant"', style="List Bullet")
doc.add_paragraph("Set Java explicitly if it is not on PATH:")
doc.add_paragraph('$env:JAVA_HOME="C:\\Program Files\\Microsoft\\jdk-21.0.13.103-hotspot"', style="List Bullet")
doc.add_paragraph('$env:Path="$env:JAVA_HOME\\bin;$env:Path"', style="List Bullet")
doc.add_paragraph("Build and run:")
doc.add_paragraph("mvn clean test", style="List Bullet")
doc.add_paragraph("mvn spring-boot:run", style="List Bullet")
doc.add_paragraph("Or run the Maven executable directly:")
doc.add_paragraph('C:\\tools\\apache-maven-3.9.9\\bin\\mvn.cmd spring-boot:run', style="List Bullet")

doc.add_heading("5. URLs", level=1)
for label, url in [
    ("Dashboard/login/register", "http://localhost:8080/"),
    ("Visitor assistant", "http://localhost:8080/a/ASSISTANT_TOKEN"),
    ("External demo", "http://localhost:8080/external_page.html?token=ASSISTANT_TOKEN"),
    ("Health endpoint", "http://localhost:8080/api/health"),
]:
    doc.add_paragraph(f"{label}: {url}")

doc.add_heading("6. Environment Variables", level=1)
doc.add_paragraph("Spring Boot reads environment variables directly. Set them in PowerShell before starting the application:")
env = [
'$env:DATABASE_URL="jdbc:h2:file:./data/assistant;MODE=PostgreSQL"',
'$env:DATABASE_USERNAME="sa"',
'$env:DATABASE_PASSWORD=""',
'$env:JWT_SECRET="a-long-random-secret"',
'$env:JWT_EXPIRE_MINUTES="480"',
'$env:ANTHROPIC_API_KEY=""',
'$env:ANTHROPIC_MODEL="claude-3-5-haiku-latest"',
'$env:CONFIDENCE_THRESHOLD="0.35"',
'$env:EMBEDDINGS_MODE="bm25-deterministic-vector"',
]
for line in env:
    doc.add_paragraph(line, style="List Bullet")

doc.add_heading("PostgreSQL Example", level=2)
for line in [
'$env:DATABASE_URL="jdbc:postgresql://localhost:5432/assistant"',
'$env:DATABASE_USERNAME="assistant"',
'$env:DATABASE_PASSWORD="change-me"',
]:
    doc.add_paragraph(line, style="List Bullet")

doc.add_heading("7. Login and Registration", level=1)
doc.add_paragraph("The live browser organization used during testing:")
doc.add_paragraph("Organization: Live Demo University", style="List Bullet")
doc.add_paragraph("Email: live-demo@example.org", style="List Bullet")
doc.add_paragraph("Password: password123", style="List Bullet")
doc.add_paragraph("Seed organization credentials:")
doc.add_paragraph("Northfield University: admin@northfield.example / password123", style="List Bullet")
doc.add_paragraph("CarePlus Health: admin@careplus.example / password123", style="List Bullet")

doc.add_heading("8. Dashboard Application Flow", level=1)
steps = [
"Register or log in.",
"Receive an organization-scoped admin JWT.",
"Open the Knowledge Base tab.",
"Upload a PDF up to 10 MB and 20 pages.",
"PDFBox extracts text page by page.",
"Text is chunked, indexed, and associated with organization, document, filename and page metadata.",
"Open the Assistant tab to copy the public URL or iframe embed code.",
"Open the public visitor chat; no login or admin JWT is used.",
"Visitors submit a question to POST /api/ask.",
"The assistant token resolves the organization on the server.",
"Hybrid retrieval returns only that organization's chunks.",
"The question classifier selects direct, policy, procedural, decision, comparison or out-of-scope flow.",
"Decision questions run Boolean, Score and Choice components in parallel.",
"Application logic combines the results into ELIGIBLE, NOT_ELIGIBLE or NEEDS_REVIEW.",
"The LLM writes the natural-language answer from only the structured result and retrieved context.",
"The citation verifier removes unsupported citations.",
"The answer and references are returned and usage events are recorded.",
]
for i, step in enumerate(steps, 1):
    doc.add_paragraph(f"{i}. {step}")

doc.add_heading("9. Package and Folder Structure", level=1)
structure = [
"src/main/java/com/example/assistant/api — REST controllers and response DTOs",
"src/main/java/com/example/assistant/config — application configuration",
"src/main/java/com/example/assistant/security — JWT and Spring Security",
"src/main/java/com/example/assistant/domain — JPA entities",
"src/main/java/com/example/assistant/repository — Spring Data repositories",
"src/main/java/com/example/assistant/service/ingest — PDF validation and chunking",
"src/main/java/com/example/assistant/service/retrieval — embeddings, RRF and retrieval",
"src/main/java/com/example/assistant/service/classifier — question classification",
"src/main/java/com/example/assistant/service/decision — Boolean, Score and Choice decisions",
"src/main/java/com/example/assistant/service/pipeline — orchestration and answer combination",
"src/main/java/com/example/assistant/service/llm — LLM interface and Anthropic/extractive adapters",
"src/main/resources/static — HTML, CSS and vanilla JavaScript",
"src/test/java/com/example/assistant — JUnit and MockMvc tests",
"sample_data — generated PDFs and test questions",
"scripts — PDF generation and database seed scripts",
]
for text in structure:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("10. Multi-Tenant Security", level=1)
for text in [
"org_id comes from the validated admin JWT or assistant token, never from a request body or query parameter.",
"Admin APIs require a JWT.",
"The public ask endpoint rejects admin JWTs.",
"Assistant tokens cannot access admin APIs.",
"Document queries and deletes require org ownership.",
"PDF files are stored below uploads/{orgId}/{docId}.pdf.",
"The uploads folder has no public static mount.",
"Regenerating an assistant token invalidates the old token immediately.",
]:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("11. Knowledge Base Limits", level=1)
for text in ["Maximum 10 PDF documents per organization", "Maximum 20 pages per PDF", "Maximum 10 MB per PDF", "PDF-only uploads", "No password-protected, corrupt, scanned or empty-text PDFs"]:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("12. API Reference", level=1)
api = [
("POST", "/api/auth/register", "Register organization and admin"),
("POST", "/api/auth/login", "Log in and receive JWT"),
("GET", "/api/org/me", "Current organization"),
("GET", "/api/documents", "List current organization's documents"),
("POST", "/api/documents", "Upload PDF"),
("DELETE", "/api/documents/{documentId}", "Delete owned document"),
("GET", "/api/assistant", "Get assistant token"),
("POST", "/api/assistant/regenerate", "Regenerate assistant token"),
("GET", "/api/assistant/embed-code", "Get embed snippets"),
("GET", "/api/usage", "Usage counts"),
("POST", "/api/ask", "Public assistant question"),
("GET", "/a/{token}", "Visitor chat page"),
]
table = doc.add_table(rows=1, cols=3)
table.style = "Table Grid"
for i, value in enumerate(["Method", "Endpoint", "Purpose"]): table.rows[0].cells[i].text = value
for method, endpoint, purpose in api:
    row = table.add_row().cells
    row[0].text, row[1].text, row[2].text = method, endpoint, purpose

doc.add_heading("13. Curl Commands", level=1)
doc.add_paragraph("Register:")
doc.add_paragraph('curl.exe -X POST http://localhost:8080/api/auth/register -H "Content-Type: application/json" -d "{\\"orgName\\":\\"Northfield University\\",\\"email\\":\\"admin@northfield.example\\",\\"password\\":\\"password123\\"}"')
doc.add_paragraph("Login:")
doc.add_paragraph('curl.exe -X POST http://localhost:8080/api/auth/login -H "Content-Type: application/json" -d "{\\"email\\":\\"admin@northfield.example\\",\\"password\\":\\"password123\\"}"')
doc.add_paragraph("Ask:")
doc.add_paragraph('curl.exe -X POST http://localhost:8080/api/ask -H "Content-Type: application/json" -d "{\\"token\\":\\"ASSISTANT_TOKEN\\",\\"question\\":\\"What GPA is required?\\"}"')

doc.add_heading("14. Docker Commands", level=1)
for line in ["docker compose up --build", "docker compose down", "docker compose down -v"]:
    doc.add_paragraph(line, style="List Bullet")

doc.add_heading("15. Test Commands and Current Results", level=1)
for line in ["mvn test", "mvn clean test", "mvn test -Dtest=IsolationTests", "mvn test -Dtest=Phase1AuthTests", "mvn test -Dtest=ComprehensiveApiTests"]:
    doc.add_paragraph(line, style="List Bullet")
doc.add_paragraph("Current verified result: 10 tests, 0 failures, 0 errors.")

doc.add_heading("16. Manual Demonstration Checklist", level=1)
checks = [
"Register and log in.",
"Verify wrong password, empty fields and duplicate email errors.",
"Open Knowledge Base and confirm the three limits.",
"Upload the Northfield scholarship PDF.",
"Confirm ready status and document metadata.",
"Copy the assistant URL and iframe code.",
"Open the public visitor chat without login.",
"Ask the GPA, year and sports scholarship eligibility question.",
"Expand How this was decided and confirm Boolean, Choice and Score values plus verdict.",
"Ask for the campus mascot and confirm no-answer behavior with no sources.",
"Open external_page.html with the token query parameter.",
"Confirm the assistant appears in the iframe.",
"Demonstrate cross-tenant isolation with CarePlus and Northfield data.",
"Regenerate the token and confirm the old URL stops working.",
]
for text in checks:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("17. Known Limitations", level=1)
for text in [
"The in-process retrieval index is memory-backed and is rebuilt after application restart by re-uploading documents.",
"The deterministic vector tie-breaker is for demos and tests, not production semantic retrieval.",
"OCR is not implemented.",
"H2 is the development database.",
"Async ingestion queue, durable BM25/vector storage, rate limiting, refresh tokens and observability are production improvements.",
]:
    doc.add_paragraph(text, style="List Bullet")

doc.add_heading("18. Main Documentation Files", level=1)
for text in ["README.md", "DEMO_SCRIPT.md", "Project_Guide.docx", ".env.example", "pom.xml", "docker-compose.yml"]:
    doc.add_paragraph(text, style="List Bullet")

footer = doc.sections[0].footer.paragraphs[0]
footer.alignment = WD_ALIGN_PARAGRAPH.CENTER
footer.add_run("AI Knowledge & Decision Assistant - Project Guide")

doc.save(out)
print(out)
