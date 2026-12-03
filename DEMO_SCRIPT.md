# 10-12 Minute Demo Script

## 0:00-1:00 Introduction
Explain the multi-tenant Knowledge & Decision Assistant and the four-plane architecture: tenant, retrieval, System 1 decisions, and LLM generation.

## 1:00-3:00 Registration and Dashboard
Register Northfield University, demonstrate login, account details, logout, and the dashboard sections.

## 3:00-5:00 Knowledge Base
Upload `Scholarship_Rules.pdf`, show filename, pages, size, status, document limit, and delete behavior. Upload a CarePlus account in a second browser or session.

## 5:00-7:00 Embed and Chat
Copy the public assistant URL and iframe snippet. Open the external demo page and ask “What GPA is required for the merit scholarship?” Show the page citation.

## 7:00-9:30 Multi-Condition Decision
Ask: “I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?” Explain that the question classifier selects the decision path. The LLM extracts facts and policy conditions, while Boolean, Score, and Choice decisions run in parallel. Application code combines the verdict and the LLM only writes the final answer.

## 9:30-11:00 Isolation
Ask Northfield about Northfield-only policy. Then ask the CarePlus assistant the Northfield question and show not-found behavior. Demonstrate that cross-org document IDs and assistant tokens cannot read another organization's data.

## 11:00-12:00 Limitations and Close
Show extractive fallback if no API key is set. Summarize the architecture, testing, and planned PostgreSQL, OCR, durable vector storage, async ingestion, rate limiting, and observability improvements.
