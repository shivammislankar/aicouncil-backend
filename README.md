# 🧠 Veritas — Backend

Veritas is a **multi-agent AI decision system** built with **Spring Boot** that simulates a council of expert personas (Analyst, Strategist, Critic, Optimizer, Synthesizer) to generate **structured, high-quality answers** for complex questions.

This repository contains the **backend service** powering Veritas.

---

## 🚀 Features

### 🧩 Multi-Agent Architecture

- **Analyst** — breaks down the problem  
- **Strategist** — plans approaches  
- **Critic** — evaluates weaknesses  
- **Optimizer** — improves efficiency & clarity  
- **Synthesizer** — produces the final answer  

---

### 🤖 Hosted LLMs with automatic failover

- Google Gemini first, rotating through five models
- Groq (`openai/gpt-oss-120b`) as the final fallback
- Models that hit a rate limit are skipped until they are available again
- Both are called through their OpenAI-compatible APIs; the model list is in `src/main/resources/application.yaml`

Each question normally makes five LLM calls, one per role. Greetings such as "hi" are answered without calling an LLM.

---

### 🔐 Authentication

- Firebase ID tokens, sent as `Authorization: Bearer <token>` and checked with the Firebase Admin SDK
- Optional email verification with a 6-digit code (off unless `OTP_ENABLED=true`)
- GitHub and Google sign-ins count as verified

---

### 🗄️ Persistence

- H2 database (file-based, in `./data`), used only for email verification
- JPA / Hibernate

---

## 🌐 API

Every endpoint except `/health` needs a Firebase ID token.

| Method and path | Purpose |
|---|---|
| `GET /health` | Health check, public |
| `POST /api/council/ask` | Ask a question: `{"question": "..."}`, up to 2,000 characters |
| `GET /api/council/admin/health` | Check for accounts with the `ADMIN` role |
| `GET /api/auth/verification-status` | Whether the account's email is verified |
| `POST /api/auth/otp/request` | Email a verification code |
| `POST /api/auth/otp/verify` | Check a code: `{"code": "123456"}` |
| `POST /api/auth/oauth-sync` | Mark a GitHub or Google account as verified |

The answer to `/api/council/ask` is in `payload`: `finalAnswer`, `confidence` (0 to 100), `flow` (each role's output) and `greeting`.

---

## 🏗️ Tech Stack

- Java 17 or newer (Docker and CI use 21)
- Spring Boot 3.5, Spring Security, Spring Data JPA
- LangChain4j
- Google Gemini and Groq
- Firebase Admin SDK
- H2 Database
- Gmail SMTP or Brevo for verification emails

---

## 💻 Run it locally

You need Java 17 or newer, a [Gemini API key](https://aistudio.google.com/apikey), a [Groq API key](https://console.groq.com/keys) and a Firebase service account file.

1. Copy `.env.example` to `.env` and fill in `GEMINI_API_KEY` and `GROQ_API_KEY`.
2. Download a service account key from the Firebase console (Project settings → Service accounts) and save it as `src/main/resources/firebase-service-account.json`. Git ignores this file. Use the same Firebase project as the frontend, or its sign-in tokens will be rejected.
3. Start the app:

   ```bash
   sh ./mvnw spring-boot:run      # macOS / Linux
   .\mvnw.cmd spring-boot:run     # Windows
   ```

4. Open <http://localhost:8080/health>. It should return `{"status":"up"}`.

The [frontend](https://github.com/shivammislankar/aicouncil-frontend) calls `http://localhost:8080` unless `VITE_API_URL` is set.

To run the unit tests, use `sh ./mvnw test`. They need the same keys and Firebase file to be present, but the CI workflow shows that placeholder values are enough.

---

## 🔑 Main environment variables

| Env var | Required | Purpose |
|---|---|---|
| `GEMINI_API_KEY` | Yes | Google Gemini |
| `GROQ_API_KEY` | Yes | Groq fallback |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | One of these, or the local file above | Service account JSON as text |
| `FIREBASE_SERVICE_ACCOUNT_PATH` | One of these, or the local file above | Path to the service account file |
| `OTP_ENABLED` | No, default `false` | Require a verified email before asking questions |
| `BREVO_API_KEY` | For email on Render | Sends email over HTTPS. Used instead of SMTP when set together with a sender address. |
| `MAIL_FROM` | With Brevo | Sender address, verified in Brevo. Defaults to `MAIL_USERNAME`. |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | For Gmail SMTP | Gmail address and app password |
| `PORT` | No, default `8080` | HTTP port |

The two `FIREBASE_` variables must be real environment variables. The app does not read them from `.env`.

---

## 🚢 Deployment

| Part | Host | Address |
|---|---|---|
| Backend | Render (`render.yaml`, `Dockerfile`) | <https://aicouncil-backend.onrender.com> |
| Frontend | Vercel | <https://ai-council-one-livid.vercel.app> |

Render deploys `main` automatically. Render's free tier blocks SMTP, so production email needs `BREVO_API_KEY` and `MAIL_FROM`.

---

## 🧪 Live test scripts

These are PowerShell scripts for Windows. All except `e2e-auth-local.ps1` run against the live backend, and they create a temporary Firebase account and delete it at the end.

| Script | Checks | Full questions asked |
|---|---|---|
| `e2e-prod.ps1` | Health, CORS, greeting, one full answer | 1 |
| `e2e-greeting.ps1` | Greeting detection (takes a few minutes because of the burst limit) | 1 |
| `e2e-latency.ps1` | Response times | 3 |
| `e2e-auth-prod.ps1` | Verification endpoints and burst limit | 0 |
| `e2e-brand.ps1` | Product name in the greeting | 0 |
| `e2e-warm.ps1` | Greeting response times | 0 |
| `verify-ratelimit.ps1` | HTTPS redirect and burst limit | 0 |
| `e2e-auth-local.ps1` | Verification endpoints on `localhost:8080`, using an existing test account | 0 |

Full questions use the shared daily LLM quota. The scripts sign in with unverified accounts, so while `OTP_ENABLED=true` their questions are refused with `403 EMAIL_NOT_VERIFIED`.

---

## Security & quota settings

All optional; defaults shown.

| Env var | Default | Purpose |
|---|---|---|
| `CORS_ALLOWED_ORIGINS` | `https://ai-council-one-livid.vercel.app` | Comma-separated frontend origins. `.env.example` sets `http://localhost:5173` for local dev. |
| `RATE_LIMIT_MAX_PER_WINDOW` / `RATE_LIMIT_WINDOW_SECONDS` | `5` / `60` | Burst limit per user. |
| `RATE_LIMIT_PER_USER_DAILY` | `25` | Questions per user per UTC day. |
| `RATE_LIMIT_GLOBAL_DAILY` | `200` | Questions per UTC day for the whole site (protects free LLM quota). |
| `COUNCIL_TIME_BUDGET_SECONDS` | `150` | Hard cap on one council run. |
| `OTP_MAX_EMAILS_PER_DAY` | `300` | Verification emails per UTC day, site-wide (Gmail limit is ~500; check your Brevo plan's limit too). |

Verified emails are written to Firebase (`emailVerified`), so they survive
redeploys; the local H2 database only holds short-lived OTP codes.
