# <img src="doc/images/ai-git-bot-new-logo.png" alt="Logo" width="32" align="left" style="margin-right: 8px;"/> AI-Git-Bot

[![License: MIT](https://img.shields.io/github/license/tmseidel/ai-git-bot)](LICENSE)
[![Docker Pulls](https://img.shields.io/docker/pulls/tmseidel/ai-git-bot)](https://hub.docker.com/r/tmseidel/ai-git-bot)
[![GitHub release](https://img.shields.io/github/v/release/tmseidel/ai-git-bot)](https://github.com/tmseidel/ai-git-bot/releases)
[![GitHub stars](https://img.shields.io/github/stars/tmseidel/ai-git-bot)](https://github.com/tmseidel/ai-git-bot/stargazers)
[![GitHub issues](https://img.shields.io/github/issues/tmseidel/ai-git-bot)](https://github.com/tmseidel/ai-git-bot/issues)

🌐 언어 선택: [English](README.md) · [中文](README.zh.md) · **한국어** · [日本語](README.ja.md)

> **Git 저장소를 위한 셀프호스트형 AI 워크플로우 자동화 플랫폼.**

- 🔍 풀 리퀸스트를 리뷰
- 🛡️ 모든 풀 리퀘스트 변경을 알려진 취약점(CVE)과 대조 검사
- 🧪 테스트 생성
- ✏️ 이슈 개선
- 🧭 새 이슈 분류 및 담당자 배정
- 🤖 이슈를 풀 리퀸스트로 변환
- 🔀 풀 리퀘스트를 병합 가능한 상태로 유지: 베이스 브랜치를 병합하고 충돌 해결
- 🎬 E2E 테스트 생성 및 실행
- 📝 문서를 코드와 동기화
- 🌍 로케일 파일 간 번역 동기화
- 💬 코드 리뷰 내에서 질문 답변
- 📊 Prometheus 메트릭으로 워크플로우 관찰

💡 GitHub Copilot 을 이미 사용 중이신가요?

> **좋습니다.**<br>
> Copilot 은 개발자의 코드 작성 속도를 높입니다. AI-Git-Bot 은 팀이 리뷰, 테스트, 이슈, 풀 리퀘스트 워크플로우를 자동화하는 데 도움을 줍니다.<br>
> 많은 팀은 두 도구를 함께 사용합니다.

## 🔌 어떤 AI 제공자든 어떤 Git 플랫폼과 조합

| AI 제공자 | Git 플랫폼 |
|---|---|
| **Anthropic** (Claude) | **Gitea** (셀프호스트) |
| **OpenAI** (+ OpenAI 호환 API) | **GitHub** / **GitHub Enterprise** |
| **Google AI / Gemini** | **GitLab** (gitlab.com & 셀프매니지드) |
| **Ollama** (로컬 LLM) | **Bitbucket Cloud** |
| **llama.cpp** (로컬 GGUF 모델, OpenAI 호환 API 경유) | **Azure DevOps** (Services & Server) |

대부분의 AI 코딩 도구와 달리, AI-Git-Bot 은 특정 Git 플랫폼이나 AI 제공자에 묶이지 않습니다.

**완전한 셀프호스트 지원. 코드는 인프라 내에 머뭅니다.**

<p align="center">
  <img src="doc/images/dashboard_ai_git_bot.PNG" alt="AI-Git-Bot 대시보드" width="800"/>
</p>

---

## 이 프로젝트는 왜 존재하나요

모든 엔지니어링 팀에는 당연히 일어나야 할 일들이 있습니다:

- 풀 리퀘스트는 신중하게 리뷰되어야 합니다
- 버그에는 회귀 테스트가 추가되어야 합니다
- 이슈에는 수용 기준이 있어야 합니다
- 문서는 코드와 동기화되어 최신 상태여야 합니다
- 프리뷰 환경은 정리되어야 합니다
- 작은 유지보수 티켓은 결국 구현되어야 합니다

누구도 이런 아이디어에 반대하지 않습니다. 문제는 다음과 같습니다:
* 불편하다는 점입니다.
* 반복적이라는 점입니다.
* 우선순위를 매기기 어렵다는 점입니다.
* 마감일이 임박하면 쉽게 미루어진다는 점입니다.

AI-Git-Bot 은 이러한 엔지니어링 잡무를 Git 플랫폼 내에서 자동으로 반복되는 워크플로우로 전환하기 위해 존재합니다.

* 새로운 개발 프로세스 없음.
* 마이그레이션 프로젝트 없음.
* 벤더 잠금 없음.

자동화를 통한 더 나은 엔지니어링 위생.

---

## AI-Git-Bot 은 누구를 위한 것인가요

### 🏢 Gitea 를 운영 중이고 최신 AI 도구링이 부족하신가요?

많은 팀이 소스 코드와 인프라에 대한 소유권을 원하기 때문에 Gitea 를 선택합니다.

불행히도 대부분의 AI 제품은 주로 GitHub 에 초점을 맞추고 있습니다.

AI-Git-Bot 은 다음을 Gitea 에 직접 제공합니다:

- AI 코드 리뷰
- AI 생성 테스트
- AI 이슈 작성
- AI 코딩 워크플로우
- AI 문서 유지관리
- 대화형 PR 토론

OpenAI, Claude, Gemini 또는 로컬 Ollama 모델을 사용하면서 개발자의 기존 워크플로우를 변경할 필요가 없습니다.

👉 개념: **「Gitea 를 위한 Copilot 스타일 워크플로우 자동화.」**

---

### 🔒 AI 는 사용하고 싶지만 코드를 외부 서비스에 보낼 수 없으신가요?

많은 조직은 규정 준수, 개인 정보 보호 또는 계약상 요구 사항으로 인해 클라우드 전용 AI 제품을 사용할 수 없습니다.

AI-Git-Bot 은 다음을 지원합니다:

- Ollama
- llama.cpp
- 셀프호스트 Git 플랫폼
- 프라이빗 네트워크
- 프로바이더 비종속 아키텍처

소스 코드, 프롬프트, 자격 증명 및 모델은 모두 귀하의 통제 하에 남습니다.

👉 개념: **「리포지토리를 SaaS 벤더에 넘기지 않고 AI 워크플로우 자동화.」**

---

### 🚀 너무 많은 엔지니어링 오버헤드로 저장소를 유지하고 있나요?

모든 저장소에는 엔지니어링 잡무가 쌓입니다:

- 리뷰
- 테스트
- 문서화
- 수용 기준
- 후속 수정

AI-Git-Bot 은 팀이 이미 생성하고 있는 이벤트로 트리거되는 반복 가능한 워크플로우로 이러한 작업을 전환합니다:

- 풀 리퀘스트 열림
- 풀 리퀘스트 다시 열림
- 새 커밋 푸시 (봇별 옵트인)
- 리뷰어 요청
- 이슈 할당
- `@bot` 멘션

👉 개념: **「지루하지만 중요한 업무를 절대 잊지 않는 AI 팀메이트.」**

---

## 작동 방식 보기

AI-Git-Bot 은 개발자가 이미 작업하는 곳에 자리합니다:

- GitHub
- GitHub Enterprise
- Gitea
- GitLab
- Bitbucket Cloud
- Azure DevOps

1. 리뷰를 할당합니다.
2. 이슈를 위임합니다.
3. 댓글에서 멘션합니다.
4. 봇이 Git 플랫폼 내에서 직접 반응합니다.

추가 대시보드 없음.

브라우저 확장 기능 없음.

Slack 봇 관리도 없음.

> 🎥 **PR 워크플로우가 실제로 동작하는 모습을 보세요:** [AI-Git-Bot — PR workflow walkthrough on YouTube](https://www.youtube.com/watch?v=MjFmZHGIO-w)

---

## 스크린샷

### 풀 리퀘스트 리뷰

AI-Git-Bot 은 풀 리퀘스트를 리뷰하고 변경 사항에 직접 실행 가능한 피드백을 남깁니다.

<details>
<summary>📸 스크린샷: 플랫폼 전반의 리뷰, 대화, 코드 에이전트</summary>

**Gitea:** <img src="doc/screenshots/gitea/screenshot_initial_code_review.png" alt="Gitea Code Review" width="600"/>

**GitHub:** <img src="doc/screenshots/github/github_code_review_with_comment.png" alt="GitHub Code Review" width="600"/>

**GitLab:** <img src="doc/screenshots/gitlab/gitlab-pull-request-with-code-review.png" alt="GitLab Code Review" width="600"/>

**Bitbucket:** <img src="doc/screenshots/bitbucket/bitbucket-code-review.png" alt="Bitbucket Code Review" width="600"/>

**코드 에이전트 (GitHub):** <img src="doc/screenshots/github/github_issue_agent_code_implementation.png" alt="GitHub Agent" width="600"/>

</details>

---

### 대화형 토론

풀 리퀘스트 토론의 어디에서든 봇을 멘션할 수 있습니다.

```text
@bot 이 구현이 왜 실패할 수 있는지 설명해 주세요
```

봇은 스레드 내에서 직접 답변하고 대화 컨텍스트를 유지합니다.

<details>
<summary>📸 스크린샷: Gitea 인라인 댓글</summary>

**Gitea:** <img src="doc/screenshots/gitea/screenshot_code_review_with_inline_comment.png" alt="Gitea Inline Comments" width="600"/>
</details>

---

### E2E 테스트 생성

PR 을 봇에 할당하거나 봇을 PR 리뷰어로 지정하면 변경 사항에 대한 Playwright 테스트 스위트를 생성하고 프리뷰 환경을 배포하며 테스트를 실행한 후 결과를 PR 에 게시할 수 있습니다.

<details>
<summary>📸 스크린샷: PR 의 E2E 테스트 생성</summary>

**GitLab:** <img src="doc/screenshots/pr-workflow/gitea-pr-with-e2e-test-run.png" alt="E2E Tests in a Pull-Request" width="600"/>
</details>

---

### 코드 에이전트

이슈를 코드 에이전트 봇에 할당하면 변경 사항을 구현하는 풀 리퀘스트를 생성할 수 있습니다.

<details>
<summary>📸 스크린샷: 이슈 구현 에이전트</summary>

**GitLab:** <img src="doc/screenshots/gitlab/gitlab_issue_agent_code_implementation.png" alt="Coding Agent in Gitlab" width="600"/>
</details>

---

## ✨ 무엇을 할 수 있나요

| 워크플로우 | 트리거 | 결과 |
|-----------|----------|------|
| **[PR 리뷰](doc/PR_WORKFLOWS_REVIEW.md)** | PR 열림 또는 리뷰 재요청 | 리뷰 코멘트 및 결과 |
| **[대화형 Q&A](doc/PR_WORKFLOWS_REVIEW.md)** | PR 댓글에서 `@bot` 멘션 | 컨텍스트 인식 대화 |
| **[이슈 → 코드](doc/CODING_AGENT.md)** | 코딩 에이전트 이슈 워크플로가 구성된 봇에 이슈 할당 | 풀 리퀘스트 |
| **[PR 유지보수](doc/PR_WORKFLOWS_PR_MAINTENANCE.md)** | 봇을 PR에 할당하거나 `@bot resolve-conflicts` | 베이스 브랜치 병합; 충돌은 코딩 에이전트가 해결하고 검증하며, 그렇지 않으면 사람에게 인계 |
| **[이슈 → 개선](doc/WRITER_AGENT.md)** | 작성 에이전트 이슈 워크플로가 구성된 봇에 이슈 할당 | 수용 기준이 있는 구조화된 이슈 |
| **[이슈 → 적합한 담당자](doc/ISSUE_TRIAGE.md)** | 이슈 열림 또는 이슈 트리아지 이슈 워크플로가 구성된 봇에 이슈 할당 | 배정 사유 코멘트 및 이슈 할당 |
| **[이슈 워크플로](doc/ISSUE_WORKFLOWS.md)** | 봇별로 구성 가능 | PR 워크플로와 독립적인 플러그형 이슈 할당 동작 |
| **[유닛 테스트 생성](doc/PR_WORKFLOWS_UNIT_TEST.md)** | PR 열림 또는 명령 트리거 | 브랜치에 커밋된 생성 테스트 |
| **[풀스택 QA](doc/PR_WORKFLOWS_E2E.md)** | PR 열림 | 프리뷰 환경에서 실행된 Playwright 스위트 |
| **[README 동기화](doc/PR_WORKFLOWS_README_SYNC.md)** | PR 열림 또는 명령 트리거 | 코드 변경에 맞춰 업데이트된 문서 |
| **[i18n 커버리지](doc/PR_WORKFLOWS_I18N_COVERAGE.md)** | PR 열림 또는 명령 트리거 | 로케일 파일 전반에 걸쳐 누락된 번역 초안 작성 |
| **[CVE 영향](doc/PR_WORKFLOWS_CVE_IMPACT.md)** | PR 열림 또는 업데이트, 또는 `@bot cve-impact` | CI가 PR의 head 커밋을 스캔(Trivy, Grype, osv-scanner); AI가 변경으로 도달 가능해지거나 완화되는 취약점을 판단; 선택적 변경 요청; 보안 대시보드 |
| **[PR 재리뷰](doc/PR_WORKFLOWS_REVIEW.md)** | 강제 푸시 또는 리뷰 요청 | 업데이트된 분석 |
| **[워크플로우 자동화](doc/PR_WORKFLOWS.md)** | Git 이벤트 | 엔지니어링 잡무 자동화 |
| **[Prometheus 메트릭](doc/DEPLOYMENT.md#metrics-prometheus)** | 내장 `/actuator/prometheus` 엔드포인트 | 리뷰, 결과, AI 사용량, 오류 및 도구 호출에 대한 운영 메트릭 |
| **[발신 Webhook](doc/OUTGOING_WEBHOOKS.md)** | 외부 시스템으로 서명된 이벤트 푸시 | 워크플로 실행, 검토 결과, 이슈 할당에 대한 영구 저장 및 재시도되는 HMAC 서명 알림 |

---

## AI-Git-Bot 이 다른 이유

많은 AI 개발 도구는 개발자의 코드 작성 지원에 초점을 맞추고 있습니다.

AI-Git-Bot 은 팀이 일관성 있게 소프트웨어를 출하할 수 있도록 지원하는데 초점을 맞춥니다.

다음만 생각하는 것이 아니라:

> "어떻게 코드를 더 빨리 쓸 수 있을까?"

AI-Git-Bot 은 다음을 고민합니다:

> "중요한 엔지니어링 작업이 건너뛰어지지 않도록 어떻게 할까?"

구체적인 예시는 다음과 같습니다:

- 모든 풀 리퀘스트 리뷰
- 회귀 테스트 추가
- E2E 커버리지 유지
- 문서를 코드와 동기화 유지
- 로케일 파일 간 번역 동기화 유지
- 이슈 품질 개선
- 배포 검증
- 반복 엔지니어링 작업 자동화

---

## 왜 Copilot 만 사용하지 않나요

GitHub Copilot 은 훌륭합니다.

사실 많은 팀은 두 도구를 함께 사용합니다.

현실적인 워크플로우는 다음과 같습니다:

```text
개발자가 Copilot 로 코드 작성
           ↓
      풀 리퀘스트 열림
           ↓
   AI-Git-Bot 이 리뷰
           ↓
   AI-Git-Bot 이 테스트 생성
           ↓
 AI-Git-Bot 이 문서 업데이트
           ↓
 AI-Git-Bot 이 배포 검증
           ↓
      결과 게시
```

Copilot 은 개발자의 코드 작성 속도를 높입니다.

AI-Git-Bot 은 코드 주변 작업을 자동화합니다.

이 목표들은 서로 보완합니다.

---

## 현재 워크플로우

### 🔍 풀 리퀘스트 리뷰

풀 리퀘스트를 자동으로 리뷰하고 다음을 제공:

- 요약 결과
- 인라인 코멘트
- 개선 제안
- 후속 토론

---

### 🛡️ CVE 영향

풀 리퀘스트가 소프트웨어를 알려진 취약점(CVE)의 영향을 받게 만드는지, 또는 하나를 해결하는지 알아봅니다.

풀 리퀘스트가 변경될 때마다 봇은:

1. CI가 head 커밋을 스캔하게 하고(Trivy, Grype, osv-scanner 등) 리포트를 가져옵니다
2. AI가 변경된 코드를 발견 항목과 대조하게 합니다
3. 영향 받는 항목과 완화된 항목을 증거와 함께 하나의 코멘트로 게시합니다
4. 선택적으로 변경을 요청하고, 해결되면 요청을 해제합니다

**보안** 페이지는 브랜치별 수치를 시간에 따라 보여줍니다.

---

### 🧭 이슈 트리아지 및 담당자 배정

이슈를 열거나(이슈 트리아지 이슈 워크플로가 구성된 봇에 이슈를 할당하면) 봇이 담당자를 결정합니다.

편집 가능한 라우팅 프롬프트를 사용해 봇은:

1. 이슈를 읽고
2. 구성된 계정 중 정확히 하나의 담당자 선택 — 사람, 봇 또는 `none`
3. 배정 사유를 코멘트로 게시
4. 이슈를 할당(`none`이면 미할당 상태 유지)

---

### 🤖 이슈 → 풀 리퀘스트

코드 봇을 이슈에 할당.

봇은 다음을 실행:

1. 이슈 읽기
2. 저장소 복제
3. 변경 사항 구현
4. 프로젝트 검증 실행
5. 풀 리퀘스트 열기

---

### 🔀 PR 유지보수

베이스 브랜치가 앞서 나가도 풀 리퀘스트를 병합 가능한 상태로 유지합니다. 코딩 에이전트가 연 풀 리퀘스트도 마찬가지입니다.

봇을 풀 리퀘스트에 할당하거나 `@bot resolve-conflicts` 를 댓글로 남기면 봇은:

1. 베이스 브랜치를 풀 리퀘스트 브랜치에 병합
2. 코딩 에이전트가 충돌을 해결하고 프로젝트 검증을 실행
3. 병합 커밋을 푸시 — 리베이스나 강제 푸시는 하지 않음
4. 충돌을 안전하게 해결할 수 없으면 풀 리퀘스트를 사람에게 인계

---

### ✏️ 이슈 개선

작성 봇을 이슈에 할당.

봇은 간략한 요구사항을 구조화된 엔지니어링 작업 항목으로 변환:

- 배경
- 요구사항
- 수용 기준
- 구현 노트

---

### 🧪 유닛 테스트 생성

풀 리퀘스트 변경 사항을 기반으로 화이트박스 유닛 테스트를 자동으로 생성.

커밋 전에 프로젝트 자체 도구로 테스트를 검증할 수 있습니다.

---

### 🎬 풀스택 QA

풀스택 QA 워크플로우는 다음을 실행:

1. Playwright 테스트 생성
2. 프리뷰 환경 배포
3. 스위트 실행
4. 결과를 풀 리퀘스트에 게시
5. PR 닫을 때 리소스 정리

---

### 📝 README 동기화

풀 리퀘스트가 변경하는 코드에 프로젝트 문서를 맞춰 유지합니다.

이 워크플로우는 PR 로 인해 README 나 기타 Markdown 문서가 부정확하거나
오래되었는지 감지한 다음, 설정된 범위 내에서 해당 문서 파일을 업데이트・추가・
삭제하고 짧은 요약을 게시합니다. Markdown 전용이며, 변경되는 모든 파일은
설정한 문서 패턴 범위 안에 유지됩니다. PR 열림 시 또는
`@bot regenerate-readme <지시>` 로 실행됩니다.

---

### 🌍 i18n 커버리지

풀 리퀘스트가 사용자 대상 문자열을 변경할 때 로케일 파일 전반에 걸쳐
번역을 동기화합니다.

이 워크플로우는 모든 로케일 파일을 설정 가능한 기준 로케일과 비교하여,
번역에 기준 로케일이 정의한 키(추가 또는 변경된 문자열)가 누락되었거나
기준 로케일이 삭제한 키가 여전히 남아 있는 경우, 로케일별로 누락된 번역의
초안을 작성하고 오래된 키를 제거합니다. `messages_*.properties` 와
`i18n/*.json` 파일을 모두 지원하며, 변경되는 모든 파일은 설정한 패턴 범위
안에 유지됩니다. PR 열림 시 또는 `@bot regenerate-i18n <지시>` 로
실행됩니다.

---

## 빠른 시작

### 빠르게 테스트하기

내장 H2 데이터베이스와 기본 설정을 사용하여 단일 Docker 명령으로 AI-Git-Bot을 빠르게 로컬 테스트하려면 실행하세요:

```bash
docker run -p 8080:8080 tmseidel/ai-git-bot:latest
```

이후:

1. `http://localhost:8080` 열기
2. 관리자 계정 생성
3. AI 통합 생성
4. Git 통합 생성
5. 봇 생성
6. webhook 설정
7. 완료

### 설정 문서로 시작하기

관리 UI를 직접 클릭하는 대신, 인스턴스를 설정 문서에서 시작할 수 있습니다.
**[gitbot.eu/trial](https://gitbot.eu/trial)** 생성기는 선택한 AI 제공자, Git 플랫폼,
워크플로로부터 브라우저에서 문서를 만들고, 이를 `APP_CONFIG_JSON`으로 담은
`docker-compose.yml`과 저장소에 붙여 넣을 웹훅 URL·시크릿을 함께 출력합니다. 입력한 값은
브라우저를 벗어나지 않습니다.

문서는 엔티티 모델의 투영입니다. 설정 테이블마다 배열이 하나씩 있고
(`adminUsers`, `aiIntegrations`, `gitIntegrations`, `workflowConfigurations`, `bots`, 그리고
선택적인 `systemPrompts`, `botToolConfigurations`, `mcpConfigurations`, `deploymentTargets`,
`eventHookEndpoints`), 필드 이름은 엔티티의 이름을 그대로 사용합니다. 따로 배우거나 동기화해야
하는 스키마는 없습니다.

- 문서는 **빈 데이터베이스에만** 적용됩니다. 즉 아직 관리 사용자가 없는 상태입니다.
  일회용 인스턴스(인메모리 H2)에서는 매 시작 시, 영구 인스턴스에서는 빈 볼륨의 첫 시작 시에만
  적용되고 그 이후에는 적용되지 않습니다. 따라서 재시작이 UI에서 바꾼 내용을 덮어쓰지 않습니다.
- 문서에서 선언한 행은 같은 이름의 시드 행을 **덮어씁니다**(필드 단위). 선언하지 않은 값은 저장된
  값이 그대로 유지되고, `selectedTools` / `selectedWorkflows`를 선언하면 기존 선택이 교체됩니다.
  가져오기는 빈 데이터베이스에서만 실행되므로 만날 수 있는 행은 Flyway 시드(`Default` 프롬프트,
  기본 도구 구성, 시드된 워크플로 구성)뿐이며, 운영자가 만든 데이터는 변경되지 않습니다.
  `defaultEntry` 플래그는 문서에서 설정할 수 없습니다.
- 기본 도구 구성은 시작 시 해당 빌드가 제공하는 모든 내장 도구로 확장됩니다(`execute-code`는
  제외). 시드는 작성 당시 존재한 도구만 나열할 수 있고 기본 행은 UI에서 편집할 수 없기
  때문입니다. 코드 실행이 기본에 포함되지 않는 이유도 같습니다. 기본 행은 한 번 기록되면 변경할 수
  없으므로, 모델이 작성한 코드를 실행해야 하는 봇에는 `execute-code`를 선택한 도구 구성을
  할당하십시오.
- 문서에는 비밀번호가 있는 관리자가 최소 한 명 있어야 합니다. 없으면 문서 전체가 거부되어 아무것도
  가져오지 않고 인스턴스는 `/setup`용 미설정 상태로 남습니다. 내보낸 문서에는 비밀번호가 없으므로
  문서로 사용하기 전에 추가하십시오.
- 자격 증명은 평문 또는 `${env:MY_API_KEY}` 같은 [시크릿 참조](doc/SECRET_REFERENCES.md)로 작성할 수
  있습니다. 참조는 가져올 때 한 번만 해석되며, 결과는 평문 값과 같은 방식으로 저장됩니다(암호화에는
  `APP_ENCRYPTION_KEY` 사용). 해석할 수 없거나 비어 있는 참조가 있으면 문서 전체가 거부됩니다. 이후
  환경 변수를 변경해도 저장된 자격 증명은 갱신되지 않습니다.
- `GET /config/export`는 현재 인스턴스를 같은 형식으로 반환합니다. UI로 구성한 인스턴스를
  문서로 바꿀 때 사용합니다. 동일한 다운로드는 관리 UI의 "시스템 설정" → "애플리케이션 일반
  설정"에 버튼으로도 있어 배너에 의존하지 않습니다.
- [`doc/examples/full-configuration`](doc/examples/full-configuration/docker-compose.yml)는
  완전한 예제입니다. 모든 엔티티의 편집 가능한 속성을 설정하고, 설명이 필요한 값에는 주석을
  달았습니다.

`APP_CONFIG_JSON`(인라인) 또는 `APP_CONFIG_FILE`(경로)을 설정하면 사용할 수 있습니다.
둘 다 설정하지 않으면 동작은 지금과 완전히 같습니다. 관리자 계정과 AI·Git 통합, 봇은 관리 UI에서
만듭니다. 문서를 설정하면 관리 UI의 배너가 매 시작 시 문서에서 재구성되는지, 빈 데이터베이스에
한 번만 초기화되었는지, 데이터베이스에 이미 데이터가 있어 무시되었는지, 아니면 가져오지
못했는지(원인은 로그에 남고 `/setup`에서 설정을 마칠 수 있습니다)를 알려 줍니다.

### 프로덕션 배포

설정된 프로덕션 또는 장기 배포의 경우, 구성에 대한 완전한 제어 권한을 제공하는 Docker Compose 접근 방식을 권장합니다:

```bash
git clone https://github.com/tmseidel/ai-git-bot.git
cd ai-git-bot
docker compose up --build -d
```

자세한 구성 지침은 **[배포 가이드](doc/DEPLOYMENT.md)**를 참조하세요.

---

## 경로 선택

### 👀 프로젝트 평가 중이신가요?

시작할 곳:

- **[The Pitch](doc/pitch/PITCH.md)**
- **[아키텍처 개요](doc/ARCHITECTURE.md)**

---

### 🏢 Gitea 를 운영 중이신가요?

시작할 곳:

- **[Gitea 설정 가이드](doc/GITEA_SETUP.md)**
- **[빠른 시작](doc/USING_THE_BOT.md)**

---

### 🔒 셀프호스트 AI 를 찾고 계신가요?

시작할 곳:

- **[배포 가이드](doc/DEPLOYMENT.md)**
- **[Ollama 통합 가이드](doc/OLLAMA.md)** (또는 OpenAI 호환 API 와 함께 vLLM)

---

### 🤖 워크플로우 자동화를 진행할 준비가 되셨나요?

시작할 곳:

- **[사용자 가이드](doc/USER_GUIDE.md)**
- **[워크플로우 문서](doc/PR_WORKFLOWS.md)**

---

### 🧑‍💻 기여하고 싶으신가요?

시작할 곳:

- **[로컬 개발 가이드](doc/LOCAL_DEVELOPMENT.md)**
- **[아키텍처 문서](doc/ARCHITECTURE.md)**

---

## 📚 문서

문서는 **[Documentation Hub](doc/README.md)** 에서 대상 독자별로 정리되어 있습니다:

| 당신은… | 여기서 시작하세요 |
|---|---|
| 👤 **사용자** — 봇이 이미 설정되어 있고 Git 플랫폼 사용 | [봇 사용](doc/USING_THE_BOT.md) |
| 🛠️ **관리자** — 소프트웨어, 봇, 워크플로우 설정 | [배포](doc/DEPLOYMENT.md) · [관리 가이드](doc/USER_GUIDE.md) |
| 🧪 **테스터** — 기능을 안전하게 시험 | [테스트 가이드](doc/TESTING_GUIDE.md) |
| 💻 **개발자** — 코드로 작업 | [로컬 개발](doc/LOCAL_DEVELOPMENT.md) · [아키텍처](doc/ARCHITECTURE.md) |

---

## 프로젝트 성숙도

### 프로덕션 지원

* GitHub
* GitHub Enterprise
* Gitea

### 🧪 커뮤니티 피드백 환영

* GitLab
* Bitbucket Cloud
* Azure DevOps

### 실험적 워크플로우

⚠️ 풀스택 QA / E2E 자동화

프로젝트에는 검증과 문제 해결을 용이하게 하는 광범위한 시스템 테스트와 샘플 환경이 포함됩니다.

버그 리포트는 언제나 환영입니다.

---

## 기술적 특징

- 🔒 `APP_ENCRYPTION_KEY` 설정 시 AES-256-GCM 시크릿 암호화
- 🤖 멀티프로바이더 AI 지원
- 🏢 멀티플랫폼 Git 지원
- 🧠 로컬 LLM 지원
- 🔌 MCP 통합
- 🧪 시스템 테스트 완료 워크플로우
- 🐳 Docker 퍼스트 배포
- 🌍 엔드투엔드 셀프호스트 지원
- ♻️ AI 프로바이더가 과부하(HTTP 503)를 보고할 때 백오프 자동 재시도 — 영향을 받는 PR 또는 이슈에 다음 시도 시각이 안내됩니다

---

## 커뮤니티

* ⭐ >100 GitHub 스타
* 🚀 >15 릴리스
* 🐳 Docker 이미지 이용 가능
* 🌍 GitHub, Gitea, GitLab, Bitbucket, Azure DevOps 사용자

## 시작하기

```bash
docker pull tmseidel/ai-git-bot:latest
```

---

## 결론

AI-Git-Bot 은 또 다른 코딩 어시스턴트가 아닙니다.

소프트웨어 출시 워크플로우를 위한 셀프호스트형 자동화 레이어입니다.

여러분의 팀이 이미 우수한 엔지니어링 관습을 알고 있지만 일관되게 실행하는 데 어려움을 겪고 있다면 — AI-Git-Bot 은 바로 그 문제를 위해 만들어졌습니다.

봇 하나를 연결하세요.

잡무는 스스로 처리되도록 하세요.

🚀 Happy shipping.

## 라이선스

[MIT](LICENSE)
