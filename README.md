<div align="center">

<img src="frontend/src/assets/brand/logo-full.png" alt="LOCORI" width="280" />

### 한 번의 방문을, 골목의 다음 방문으로

골목 상권을 위한 **공동 예약 CRM**

[**서비스 바로가기 →**](https://alley-crm.vercel.app) · [기획 저장소](https://github.com/Leave-421/alley-crm-docs)

![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.1-6DB33F?logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.4-4479A1?logo=mysql&logoColor=white)
![React](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)
![Vite](https://img.shields.io/badge/Vite-8-646CFF?logo=vite&logoColor=white)

</div>

> [!NOTE]
> 화면의 가게 · 손님 · 금액은 모두 시연용 가상 데이터입니다. 실제 결제는 일어나지 않습니다.

<p align="center">
  <a href="#intro">소개</a> ·
  <a href="#flow">핵심 흐름</a> ·
  <a href="#try">직접 써 보기</a> ·
  <a href="#stack">기술 스택</a> ·
  <a href="#structure">구조</a> ·
  <a href="#run">로컬 실행</a> ·
  <a href="#collab">협업</a> ·
  <a href="#team">팀</a>
</p>

<br />

<table align="center">
  <tr>
    <td align="center" width="160"><h2>15</h2>참여 가게</td>
    <td align="center" width="160"><h2>3</h2>역할별 화면</td>
    <td align="center" width="160"><h2>331</h2>머지된 PR</td>
    <td align="center" width="160"><h2>1,061</h2>백엔드 테스트</td>
  </tr>
</table>
<p align="center"><sub>PR · 테스트 수는 2026-11-20 ~ 12-06 기준</sub></p>

---

<a id="intro"></a>

## 🏘️ 어떤 서비스인가요

골목에 놀러 가면 보통 한 가게에서 끝납니다. 손님은 다음 가게를 또 따로 찾아야 하고, 사장님은 옆 가게 손님을 우리 가게로 이어 받을 방법이 없고, 상인회는 공동마케팅이 실제 방문으로 이어졌는지 알 수 없습니다.

LOCORI는 한 골목의 가게들이 **함께 쓰는** 예약 서비스입니다. 식당을 예약한 손님에게 그 골목의 다음 가게를 이어서 추천하고, 실제 방문으로 이어진 소개만 성과로 셉니다.

| 🙋 손님 | 🧑‍🍳 사장님 | 🏛️ 상인회 |
| --- | --- | --- |
| 3D 골목 지도에서 가게를 고르고, 식당부터 카페까지 **하루 코스를 한 번에 예약**합니다 | 예약을 실시간으로 받고 **방문 완료**를 누르면 소개가 확정됩니다. 단골과 추천 손님을 한 화면에서 관리합니다 | 가게 사이 **방문 흐름과 재방문율**을 숫자로 보고, 공동 기금으로 상인회 쿠폰을 발행합니다 |

### 화면

<table>
  <tr>
    <td align="center" width="33%"><img src="docs/images/readme/home-m.png" alt="손님 홈: 오늘의 코스" /></td>
    <td align="center" width="33%"><img src="docs/images/readme/alley-m.png" alt="3D 골목 지도" /></td>
    <td align="center" width="33%"><img src="docs/images/readme/owner-m.png" alt="사장님 예약 관리" /></td>
  </tr>
  <tr>
    <td align="center"><b>손님 홈</b><br /><sub>지금 시간대의 오늘의 코스</sub></td>
    <td align="center"><b>3D 골목 지도</b><br /><sub>스크롤해서 골목 안으로 걸어 들어가기</sub></td>
    <td align="center"><b>사장님 예약 관리</b><br /><sub>실시간 예약 · 방문 처리</sub></td>
  </tr>
</table>

<table>
  <tr>
    <td align="center" width="50%"><img src="docs/images/readme/association-d.png" alt="상인회 대시보드" /></td>
    <td align="center" width="50%"><img src="docs/images/readme/association-flow-d.jpg" alt="상인회 방문 흐름 지도" /></td>
  </tr>
  <tr>
    <td align="center"><b>상인회 대시보드</b><br /><sub>수락률 · 재방문율 · 소개 수수료</sub></td>
    <td align="center"><b>방문 흐름 지도</b><br /><sub>가게 사이에서 확인된 연계 방문</sub></td>
  </tr>
</table>

<a id="flow"></a>

## 🔁 핵심 흐름

```mermaid
flowchart LR
    A["손님<br/>식당 예약"] -->|다음 코스 추천| B["손님<br/>카페 예약"]
    B --> C["카페 사장님<br/>방문 완료 · 금액 입력"]
    C -->|결제 금액의 4%| D[("공동 기금")]
    D --> E["상인회<br/>쿠폰 발행"]
    E -.->|다시 골목으로| A
```

- 🧭 **코스 추천:** 이 가게 손님들이 같은 날 자주 찾은 곳(최대 2곳)에 공공데이터 기반 지역 인기 가게를 섞어 3곳을 추천합니다. 홈에서는 지금 시간대에 많이 다닌 동선을 '오늘의 코스'로 보여 줍니다.
- ✅ **실제 방문만 성과:** 추천을 보여 준 것만으로는 세지 않습니다. 사장님이 방문 완료를 눌러야 소개가 확정되고 수수료가 공동 기금으로 갑니다.
- 🔒 **개인정보 보호:** 사장님에게는 '추천으로 왔어요'만 보이고, 다른 가게 방문 기록은 보이지 않습니다. 손님이 5명 미만인 통계는 숨깁니다.

<a id="try"></a>

## 🎬 직접 써 보기

[alley-crm.vercel.app](https://alley-crm.vercel.app)에서 역할별 시연 계정으로 로그인해 볼 수 있습니다.

| 역할 | 계정 | 먼저 볼 화면 |
| --- | --- | --- |
| 🙋 손님 | `democustomer` | 홈의 오늘의 코스 → 골목 지도 → 예약 후 다음 코스 추천 |
| 🧑‍🍳 사장님 | `demoowner` (S01 아침볕 커피) | 예약 관리 → 방문 완료 → 고객 카드 |
| 🏛️ 상인회 | `demoassoc` | 대시보드 → 방문 흐름 지도 → 공동 기금 · 쿠폰 |

> [!TIP]
> 비회원으로 예약하면 예약번호와 전화번호로 「비회원 예약 조회」에서 다시 찾을 수 있습니다.

<a id="stack"></a>

## 🛠️ 기술 스택

| 영역 | 사용 기술 |
| --- | --- |
| 백엔드 | Java 21 · Spring Boot 4 · Spring Data JPA · Flyway · Spring Security · SSE |
| 데이터베이스 | MySQL 8.4 (운영: TiDB Cloud) |
| 프론트엔드 | React 19 · Vite 8 · React Router · Motion |
| 테스트 | JUnit 5 · Testcontainers(실제 MySQL) |
| 배포 | Vercel(화면) · Render(서버) · TiDB Cloud(DB) |
| 협업 | GitHub Actions CI · CodeRabbit · Claude Code |

<a id="structure"></a>

## 🧱 구조

데이터는 하나, 화면은 역할마다 다릅니다. 서버는 도메인별 패키지로 나눈 **모듈형 모놀리스**입니다. 예약 · 쿠폰 · 잔액을 한 트랜잭션으로 처리하기 위해서입니다.

```text
alley-crm/
├─ backend/                 Spring Boot 서버
│  └─ src/main/java/com/alleycrm/
│     ├─ reservation/       예약 · 정원 · 변경 · 취소
│     ├─ recommend/         코스 추천 · 오늘의 코스
│     ├─ settlement/        소개 수수료 · 월 정산
│     ├─ wallet/            가상 잔액 · 공동 기금
│     ├─ coupon/            가게 · 상인회 쿠폰
│     ├─ analytics/         방문 흐름 · 재방문 지표
│     ├─ notification/      알림 · 실시간(SSE)
│     ├─ account/ store/ customer/ setting/ visitreport/
│     └─ seed/              시연 데이터
├─ frontend/                React 웹앱 (모바일 우선 반응형)
│  └─ src/{pages, map, api, routes, layouts, components}
├─ docs/                    API 계약(CONTRACTS*.md) · 배포(DEPLOY.md)
└─ compose.yaml             로컬 MySQL
```

API 경로 · 요청 · 응답 · 에러 코드는 [`docs/CONTRACTS.md`](docs/CONTRACTS.md)와 [`docs/CONTRACTS_API.md`](docs/CONTRACTS_API.md)가 기준입니다.

<a id="run"></a>

## 💻 로컬에서 실행하기

> [!IMPORTANT]
> **준비물:** JDK 21 · Node 24(`.nvmrc`) · Docker Desktop

```powershell
git clone https://github.com/Leave-421/alley-crm.git
cd alley-crm
Copy-Item .env.example .env      # 비밀번호를 바꿉니다. .env는 커밋되지 않습니다
docker compose up -d --wait      # 로컬 MySQL

# 백엔드 → http://localhost:8080
cd backend
.\gradlew.bat bootRun

# 프론트엔드 → http://localhost:5173
cd frontend
npm ci
npm run dev
```

**테스트**

```powershell
cd backend;  .\gradlew.bat test                 # Docker 필요(Testcontainers)
cd frontend; npm run lint; npm run build
```

<details>
<summary><b>시연 데이터 넣기</b></summary>

> [!WARNING]
> 직접 만든 계정과 설정까지 **로컬 DB의 모든 데이터를 지웁니다**(마이그레이션 기록은 남김). 웹 서버를 끄고 돌립니다.

```powershell
cd backend
.\gradlew.bat bootRun --args="--spring.profiles.active=seed"                               # 검사만(dry-run), DB 안 바꿈
.\gradlew.bat bootRun --args="--spring.profiles.active=seed --seed.confirm=reset-all-data" # 로컬 DB를 모두 지우고 다시 넣음
```

- 로컬 DB(localhost · 127.0.0.1 · compose `mysql`)만 지웁니다. 운영 프로필(`prod`)과 함께 켜면 거부합니다.
- **먼저 dry-run으로 대상을 확인합니다.** 첫 줄에 `[seed] 대상 DB 127.0.0.1:13306/alley_crm · 프로필 [seed]`처럼 대상 DB가 나옵니다. 지우려는 DB와 다르면 실행하지 않습니다.
- 넣는 것: 골목 1개 · 참여 가게 15곳 · 가상 손님과 방문 기록 · 휴업 사례 · 시연 계정 3개. 날짜는 시드를 돌린 날 기준이라 시연 직전에 다시 넣습니다.
- 시연 계정: 손님 `democustomer` · 사장님 `demoowner`(S01 아침볕 커피) · 상인회 `demoassoc`. 비밀번호는 `.env`의 `DEMO_CUSTOMER_PASSWORD` · `DEMO_OWNER_PASSWORD` · `DEMO_ASSOCIATION_PASSWORD`로 정합니다(비어 있으면 그 계정은 건너뜀).

</details>

<a id="collab"></a>

## 🤝 협업 방식

- **계약 먼저:** 기획 문서 → API 계약 문서 → 이슈 순서로 맞추고, API가 바뀌면 계약 문서와 코드를 한 PR에서 함께 고칩니다.
- **PR로만 합칩니다:** 이슈마다 `<type>/<이슈번호>-<설명>` 브랜치를 만들고, 승인 1명과 CI(프론트 lint · build, 백엔드 test · bootJar) 통과 후 Squash and merge 합니다. PR 본문에는 `Closes #N`을 적습니다.
- 자세한 규칙: 기획 저장소 [`docs/plan/Git 전략.md`](https://github.com/Leave-421/alley-crm-docs/blob/main/docs/plan/Git%20%EC%A0%84%EB%9E%B5.md)

<details>
<summary><b>저장소 설정 (관리자 참고)</b></summary>

`setup.ps1`로 적용했습니다. 바꾸면 이 표도 고칩니다.

| 설정 | 값 |
| --- | --- |
| `main` 규칙(ruleset `main-protection`) | PR 필수 · 승인 1명 · force push 금지 · 삭제 금지 · 관리자 예외 없음 |
| 필수 status check | `frontend (lint · build)` · `backend (test · bootJar)` |
| 머지 방식 | squash만, 머지 후 브랜치 자동 삭제 |
| 라벨 | `.github/labels.yml` (기본 라벨은 `bug`만 남김) |
| Code Owners 리뷰 필수 | 끔 (CODEOWNERS는 리뷰어 자동 지정용) |
| CodeRabbit | 자동 리뷰 끔, 필요할 때 PR 코멘트 `@coderabbitai review` |

</details>

<a id="team"></a>

## 👥 팀

| 이름 | 담당 |
| --- | --- |
| 황하윤 | 손님 화면 · 3D 골목 지도 |
| 이서연 | 사장님 화면 · 상인회 대시보드 |
| 조연익 | 계정 · 알림 · 분석 API |
| 우석민 | 예약 · 정산 · DB 설계 |
| 정주희 | 코스 추천 · 쿠폰 · 시드 데이터 |

## 🤖 AI 도구 사용 정책

Claude Code 등 AI 도구는 팀원이 아닙니다. Collaborator · Reviewer · CODEOWNERS · 커밋 작성자 · `Co-authored-by`에 올리지 않습니다. 규칙과 절차는 AI에게 주되, 리뷰 · 승인 · 머지는 사람이 합니다(`CLAUDE.md`).
