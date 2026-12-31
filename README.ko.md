# FluxGate Studio

**FluxGate Studio**는 [FluxGate](https://github.com/OpenFluxGate/openfluxgate-core) 분산 Rate Limiting 시스템의 규칙을 관리하기 위한 웹 기반 관리 플랫폼입니다.

[English](README.md)

Studio **0.7.1**은 **FluxGate core 0.7.0**으로 빌드합니다. 0.7.0부터 Studio와 core는 앞의 두 자리가 같은 번호를 쓰므로, Studio 0.7.x에는 core 0.7.x를 쓰면 됩니다. API와 UI를 같은 릴리스의 한 쌍으로 설치합니다. [변경 이력](CHANGELOG.md)과 [릴리스 노트](docs/releases/0.7.1.ko.md)를 확인합니다.

이 저장소는 `fluxgate-studio-admin-api`, `fluxgate-studio-ui-nextjs`와 선택 구성요소인 `fluxgate-studio-mcp`를 담당합니다. 별도 FluxGate core 저장소가 제공하는 엔진·MongoDB repository를 사용하며 Envoy 판정 서비스는 core 저장소에 있습니다. draft 규칙 편집과 immutable policy의 게시는 별도 작업입니다. LTS / Envoy와 함께 사용하는 빌드 계약 및 게시 API는 [deploy/README.md](deploy/README.md)를 참고하세요. 로컬 Git worktree 이름은 개발용 checkout 이름이며 제품 구성요소가 아닙니다.

> **🚀 라이브 데모** - 설치 없이 바로 체험:
>
> | 데모 | 설명 | 링크 |
> |------|------|------|
> | **FluxGate Studio** | Rate Limit 규칙 관리를 위한 어드민 UI | [데모 열기](https://studio.openfluxgate.org/) |
> | **FluxGate API** | Swagger UI가 포함된 Rate Limiting API | [Swagger 열기](https://demo.openfluxgate.org/swagger-ui/index.html) |


## 아키텍처

```
┌─────────────────┐     ┌──────────────────┐     ┌─────────────┐
│  FluxGate       │     │  FluxGate Studio │     │  Keycloak   │
│  Studio UI      │────▶│  Admin API       │────▶│  (인증)      │
│  (Next.js)      │     │  (Spring Boot)   │     │             │
└─────────────────┘     └──────────────────┘     └─────────────┘
                               │
                               ▼
                        ┌─────────────┐
                        │  MongoDB    │
                        │  (규칙 저장) │
                        └─────────────┘
```

## 주요 기능

- **모니터링 콘솔**: 서비스가 남긴 판정 이력(`rate_limit_events`)으로 허용·차단 추이, 많이 차단된 키, 규칙 묶음별 마지막 판정을 보여 줍니다. Redis는 읽지 않습니다.
- **규칙 관리**: 규칙 묶음별 표, 한도의 실제 의미 문장(`60s·30`은 "처음 30회 연속, 이후 2초마다 1회"), 저장 전 바뀐 값 확인
- **키 조회**(admin): 특정 키가 지금 막혀 있는지, 언제 풀리는지, 최근 판정. 조회는 변경 기록에 먼저 남깁니다.
- **변경 기록**(admin): 누가 무엇을 만들고, 바꾸고, 지우고, 가져오고, 게시했는지와 누가 어떤 키를 조회했는지
- **인증**: Keycloak OAuth2/OIDC. `ROLE_USER`는 읽기(키는 마스킹), `ROLE_ADMIN`은 쓰기
- **Grafana 스타일 대시보드**: 시간 범위 프리셋(5분~24시간), 시계열 드래그 확대와 축소, 자동 갱신(끄기·10s·30s·1m), 모든 패널을 거르는 규칙 묶음 변수, 접히는 행, 패널 메뉴(크게 보기·데이터 보기·CSV), TV 모드(`?kiosk`, Esc로 끝내기). 대시보드 상태는 주소(`?from=now-1h&to=now&refresh=10s&ruleSet=...`)에 남아 링크로 같은 화면을 열 수 있습니다.
- **다크 기본**, 라이트·시스템 테마, 한국어·영어
- **규칙 시뮬레이션**: 규칙 구간에 몰아치는 요청을 미리 계산
- **AI 앱 연결**(선택): Claude Code, Codex 같은 앱이 읽기 전용 [MCP 서버](fluxgate-studio-mcp/README.ko.md)로 규칙, 게시된 정책, 트래픽 집계를 읽습니다. 사용자는 Studio 계정으로 로그인합니다. 연결 방법은 콘솔의 **AI 앱 연결 (MCP)** 화면에 나옵니다. 허용하면 앱이 [규칙 변경을 준비](fluxgate-studio-mcp/README.ko.md#규칙-바꾸기)할 수도 있습니다. 관리자가 콘솔에서 확인하기 전에는 아무것도 저장되지 않습니다.

## 기술 스택

### 프론트엔드 (fluxgate-studio-ui-nextjs)
- Next.js 16
- React 19
- TypeScript
- Tailwind CSS 4
- NextAuth.js (Keycloak OAuth2)

### 백엔드 (fluxgate-studio-admin-api)
- Spring Boot 3.5.16
- Spring Security OAuth2 Resource Server
- FluxGate Core 라이브러리
- MongoDB

### MCP 서버 (fluxgate-studio-mcp, 선택)
- Java 21, Spring Boot 4.2.1
- Spring AI 2.1.1 (Model Context Protocol)

### 인프라
- Keycloak (인증 서버)
- MongoDB (규칙 저장소)
- Docker Compose

## Admin API의 뷰와 스트리밍 정책

Studio 화면은 Next.js가 렌더링하고, Admin API는 결정 이벤트를 페이지 단위의 JSON으로 반환합니다. Spring MVC 디스패처는 애플리케이션 뷰를 거부해 뷰 리졸버와 렌더러의 호출을 막습니다. 컨트롤러와 예외 처리기가 Spring emitter, 스트리밍 응답 또는 reactive publisher를 반환하면 MVC가 스트림을 시작하기 전에 HTTP 406을 반환합니다. `ResponseEntity`로 감싼 본문에도 적용됩니다. 이벤트 API에 `application/json`을 요청하면 정상 조회되며, SSE만 요청하면 HTTP 406을 받습니다. 프레임워크의 HTML 오류 경로는 상태 코드를 담은 고정 페이지를 반환합니다.

Studio 0.7.1은 그 계열의 마지막 공개 버전인 Spring MVC 6.2.19를 유지합니다. 이 설정은 두 보안 권고에 해당하는 렌더링 기능을 Studio에서 차단합니다. 서블릿 코드, 렌더링 라이브러리 또는 오류 리졸버를 추가한 배포 환경은 적용 범위를 다시 검증하고, 해당 환경에서 사용할 수 있는 Spring 수정판으로 업그레이드하세요. [XSLT 뷰 권고](https://spring.io/security/cve-2026-47884/) · [SSE 뷰 조각 권고](https://spring.io/security/cve-2026-47890/)

## 빠른 시작

### 사전 요구사항

컨테이너 실행에는 BuildKit을 지원하는 Docker와 Docker Compose 2.17 이상이 필요합니다
([named build context](https://docs.docker.com/reference/compose-file/build/#additional_contexts)).
네이티브 개발에는 Java 21과 Node.js 22 LTS도 사용합니다. Maven은 `./mvnw`로 실행합니다.
별도 표시가 없는 명령은 **Studio 저장소 루트**에서 실행하세요.

### 옵션 A — Docker Compose

Admin API 이미지는 고정된 Git revision에서 짝이 맞는 core `0.7.0` 의존성을 빌드합니다.
호스트의 Maven 캐시나 사전에 설치한 core JAR은 필요하지 않습니다.
서버의 장기 지원(LTS) 범위는 정해져 있지 않습니다. 배포 전에
[짝이 맞는 빌드와 보안 범위](deploy/README.md#paired-core-artifacts)를 확인하세요.

1. hosts 파일에 `127.0.0.1 keycloak`을 추가합니다. 토큰 검증을 위해 브라우저와 컨테이너의
   Keycloak issuer URL은 포트까지 같아야 합니다.
2. 전체 스택을 시작합니다.

```bash
docker compose up --build
```

`http://localhost:3000`에서 `admin/admin`(관리자) 또는 `user/user`(읽기 전용)로 로그인합니다.
Swagger는 `http://localhost:8090/swagger-ui.html`, Keycloak 관리는 `http://keycloak:8080/admin`입니다.
3000·8080·8090·18080·27017·6379 포트가 비어 있어야 합니다.

이 스택의 비밀번호는 누구나 볼 수 있으므로, 포트는 스택을 실행한 컴퓨터에서만 접속할 수 있습니다. Linux에서 Docker Engine이
28보다 낮으면 같은 로컬 네트워크의 다른 컴퓨터도 여전히 접속할 수 있습니다. 다른 컴퓨터에서 콘솔을 쓰려면 SSH 포트
포워딩으로 3000번과 8080번 포트를 연결하고, 그 컴퓨터의 hosts 파일에도 `127.0.0.1 keycloak`을 추가합니다. 다른 컨테이너의
서비스는 이 스택의 네트워크에 연결한 뒤 `fluxgate-mongo:27017`과 `fluxgate-redis:6379`를 씁니다.

다른 프로그램이 이미 포트를 쓰고 있어도 Docker가 스택을 시작할 때가 있습니다. `http://localhost:3000`에 다른 프로그램이
나오면 그 프로그램을 끕니다.

고정된 Git 소스 대신 짝이 맞는 로컬 core checkout을 사용하려면:

```bash
FLUXGATE_CORE_SOURCE=/absolute/path/to/core docker compose build admin-api
```

이 스택은 `dev` API 프로필, 공개된 로컬 예제 자격증명과 개발용 알림 서명 키를 사용합니다.
리로드 알림을 받는 Java SDK 서비스에는 같은 `FLUXGATE_CONTROL_SECRET` 값을 공급해야 합니다.
Envoy 게시 정책의 적용은 Mongo 활성 정책을 읽으므로 이 알림에 의존하지 않습니다.
배포 전에 개발 기본값을 교체하고 [운영 체크리스트](README.md#production-checklist)를 확인하세요.
`docker compose down`으로 중단하면 named volume의 데이터는 유지됩니다.

#### AI 앱 연결 (선택)

이 스택에 MCP 서버를 더하려면 Compose 파일을 하나 더 지정해 시작합니다. 8091 포트도 비어 있어야 하고, hosts 파일의 줄에는
이름을 두 개 더해 `127.0.0.1 keycloak keycloak.localhost studio.localhost`로 적습니다. 이때 Studio는
`http://studio.localhost:3000`에서 엽니다.

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml up --build
```

그러면 콘솔의 **AI 앱 연결 (MCP)** 화면에 Claude Code나 Codex를 이 스택에 연결하는 명령과, 앱에 규칙 변경을 부탁하는 방법이
나옵니다.

멈출 때도 두 파일을 모두 지정합니다. 기본 파일만 지정하면 MCP 서버가 계속 실행됩니다.

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml down
```

Claude Code, Codex 등을 연결하는 방법과 운영 중인 환경에 추가하는 순서는
[MCP 서버 README](fluxgate-studio-mcp/README.ko.md#ai-앱-연결)에 있습니다.

### 옵션 B — API·UI 네이티브 실행

먼저 [Paired core artifacts](deploy/README.md#paired-core-artifacts)의 안내대로 짝이 맞는 core를
별도 Maven 저장소에 빌드합니다. API 터미널에서 `FLUXGATE_M2_DIR`를 유지하세요.
Maven Central의 core `0.7.0`을 써도 됩니다. 그때는 `-Dmaven.repo.local`을 빼고 실행합니다. 더 낮은 버전은 맞지 않습니다.

Studio 저장소 루트에서 시작합니다. hosts 설정은 옵션 A와 같습니다.

```bash
docker compose up -d keycloak mongo redis
cd fluxgate-studio-admin-api
export KEYCLOAK_ISSUER_URI=http://keycloak:8080/realms/fluxgate
export KEYCLOAK_JWK_SET_URI=http://keycloak:8080/realms/fluxgate/protocol/openid-connect/certs
export FLUXGATE_REDIS_URI=redis://localhost:6379
export FLUXGATE_CONTROL_SECRET=local-dev-notifier-secret-change-me
./mvnw -B -Dmaven.repo.local="$FLUXGATE_M2_DIR" clean verify spotless:check
./mvnw -Dmaven.repo.local="$FLUXGATE_M2_DIR" spring-boot:run -Dspring-boot.run.profiles=dev
```

다른 터미널의 Studio 저장소 루트에서 [UI 환경변수 예시](#ui-envlocal)를 참고하여
`fluxgate-studio-ui-nextjs/.env.local`을 만든 뒤 실행합니다.

```bash
cd fluxgate-studio-ui-nextjs
npm ci
npm run dev
```

API는 `http://localhost:8090`, UI는 `http://localhost:3000`입니다. 번들된 dev realm에는 API용 audience
mapper가 없어 로컬에서는 `dev` 프로필을 사용합니다. 운영 프로필은 audience 검증을 유지합니다.

## 설정

### 환경 변수

#### UI (.env.local)

```env
# 서버 전용. 브라우저는 /api/proxy/**를 호출하며 BFF가 토큰을 첨부합니다.
ADMIN_API_URL=http://localhost:8090

# NextAuth
NEXTAUTH_URL=http://localhost:3000
NEXTAUTH_SECRET=your-secret-key

# Keycloak
KEYCLOAK_CLIENT_ID=fluxgate-studio
KEYCLOAK_CLIENT_SECRET=fluxgate-studio-secret
KEYCLOAK_ISSUER=http://keycloak:8080/realms/fluxgate

# MCP 서버를 쓸 때만 지정합니다. MCP 서버와 같은 주소를 넣으면
# 콘솔의 AI 앱 연결 화면에 그 주소가 들어간 연결 명령이 나옵니다.
STUDIO_MCP_PUBLIC_URL=
# 이 콘솔을 여는 주소입니다. MCP 서버에도 같은 값을 넣으면 AI 앱이 규칙 변경을 준비하고,
# 관리자가 이 콘솔에서 확인하고 저장할 수 있습니다. 쓰지 않으면 비워 둡니다.
STUDIO_CONSOLE_URL=
```

#### Admin API (application.yml)

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: http://keycloak:8080/realms/fluxgate

fluxgate:
  mongo:
    enabled: true
    uri: mongodb://fluxgate:fluxgate123@localhost:27017/fluxgate?authSource=admin
    database: fluxgate
    rule-collection: rate_limit_rules
  studio:
    rules:
      check-redis-limits: ${STUDIO_CHECK_REDIS_LIMITS:true}  # "서비스가 처리하지 못하는 한도" 참고
```

게시된 정책은 `<rule-collection>_policies`와 `<rule-collection>_revisions` 컬렉션에 있습니다. 콘솔은 규칙을 저장하거나
켜고 끄기 전에 규칙 묶음에 게시된 정책이 있는지 확인하고, 변경을 준비하는 MCP 서버의 도구도 확인합니다. MongoDB 권한을
컬렉션별로 부여한다면, 정책을 게시하지 않더라도 Studio 계정에 두 컬렉션의 조회 권한을 줍니다.

### Keycloak 설정

`docker/fluxgate-realm.json`에 포함된 설정:

- **Realm**: `fluxgate`
- **Client**: `fluxgate-studio` (confidential)
- **사용자**:
  | 사용자명 | 비밀번호 | 역할 |
  |----------|----------|-------|
  | admin | admin | admin, user |
  | user | user | user |

Keycloak 관리 콘솔: `http://keycloak:8080/admin` (admin/admin)

### Studio 역할별 메뉴

관리자는 **설정 → 역할별 메뉴**에서 역할과 화면을 선택하고, 첫 화면을 미리 본 뒤 저장합니다. 기본값은 관리자에게 여섯 메뉴 전체, 조회자에게 개요·규칙·설정입니다. 관제용 조회자에게 개요만 보여 주려면 조회자에서 개요 하나를 선택해 저장합니다. 닫은 기능은 이미 열려 있는 탭에서도 다음 요청부터 접근이 제한됩니다.

Keycloak에서 기존 realm 역할인 `admin`과 `user`를 부여하고, Studio는 MongoDB에 메뉴 구성을 저장하고 변경 기록을 남깁니다. 두 역할을 모두 가진 계정에는 관리자 구성이 적용됩니다. 키 조회·판정 이벤트·변경 기록은 관리자 역할이 필요합니다. 관리자는 언제든 설정을 열어 메뉴를 복원할 수 있습니다.

배포할 때는 모든 Admin API 인스턴스를 먼저 올리고 인증된 `GET /api/me`가 각 인스턴스에서 `menus`를 반환하는지 확인한 뒤 UI를 전환합니다. 이전 API는 기존 역할 기준으로 접근을 허용합니다. 역할별 제한을 적용한 뒤에는 UI를 롤백할 때도 메뉴 정책을 지원하는 API가 요청을 처리하도록 합니다.

메뉴 변경은 `<STUDIO_AUDIT_COLLECTION>_menu_policy` 컬렉션에 기록합니다. 기본 이름은 `studio_audit_log_menu_policy`입니다. Studio의 변경 기록 화면은 두 컬렉션을 함께 조회하며, 이전 API에서도 기존 감사 이력을 읽을 수 있습니다. MongoDB 권한을 컬렉션별로 부여하는 경우 새 컬렉션에 조회·삽입·수정 권한이 필요합니다. 감사 보관 기간은 기존 컬렉션과 맞추고, Studio가 인덱스를 관리하는 배포에서는 인덱스 생성 권한도 부여합니다.

## API 엔드포인트

### 대시보드
- `GET /api/dashboard/stats` - 대시보드 통계 조회

### 규칙
- `GET /api/rules` - 전체 규칙 목록 조회
- `GET /api/rules/{id}` - ID로 규칙 조회
- `POST /api/rules` - 새 규칙 생성
- `PUT /api/rules/{id}` - 규칙 수정
- `DELETE /api/rules/{id}` - 규칙 삭제
- `PATCH /api/rules/{id}/toggle` - 규칙 활성화/비활성화 토글
- `GET /api/rule-set-status?ruleSetId=` - 규칙 묶음에 게시된 정책이 있는지와 차단 목록에 있는 키의 개수(`{published, deniedKeys}`)

규칙 생성과 수정에는 `?prepared=true`를 붙일 수 있습니다. AI 앱이 준비한 변경처럼 주소로 받은 변경을 저장할 때 콘솔이 붙이며, 변경 기록에 표시됩니다. 호출한 쪽이 붙이는 값이라 참고용입니다.

### 모니터링, 키 조회, 변경 기록
- `GET /api/me` - 현재 사용자, 역할, 쓰기 가능 여부와 이용할 수 있는 메뉴 ID
- `GET /api/settings/menus` (admin) - 현재 버전과 역할별 메뉴 목록 `admin`, `user` 조회
- `PUT /api/settings/menus` (admin) - 조회한 버전으로 두 목록을 저장. 다른 관리자가 먼저 저장하면 HTTP 409 반환
- `GET /api/monitoring/overview?window=5m|15m|1h|6h|24h` 또는 `?from=&to=`(epoch ms, 최대 24시간) - 전체와 규칙 묶음별 판정
- `GET /api/monitoring/timeseries?window=&ruleSetId=` - 구간별 허용·차단 건수
- `GET /api/monitoring/top-rejected?window=&ruleSetId=&limit=` - 많이 차단된 클라이언트 라벨을 모든 역할에 마스킹하고 기존 fingerprint로 구분합니다
- `GET /api/keys/transforms` (admin) - 키 변환 목록
- `POST /api/keys/decisions` (admin) - 키 조회. 먼저 감사 기록을 남기며 실패하면 503을 반환합니다. 응답의 클라이언트 식별자는 마스킹합니다
- `GET /api/audit` (admin) - 변경 기록 검색. 클라이언트 식별자는 마스킹하고 운영자 정보는 유지합니다
- `GET /api/audit/{id}` (admin) - 변경 기록 한 건. 클라이언트 식별자는 마스킹하고 운영자 정보는 유지합니다

규칙과 정책 변경은 성공한 뒤 변경 기록에 남깁니다. 기록에 실패하면 변경은 유지하고 응답에 `X-Studio-Audit: failed`를 붙이며, 콘솔이 경고를 띄웁니다.

설정은 `fluxgate.studio.monitoring.*`(이벤트 DB와 컬렉션, 인덱스 자동 생성, 캐시 10초, 쿼리 제한 5초, 키 변환)과 `fluxgate.studio.audit.*`(컬렉션, 보관 기간 기본 730일)입니다. 기동할 때 이벤트 컬렉션에 인덱스 세 개(`{timestamp: 1}`, `{ruleSetId: 1, timestamp: 1}`, `{userId: 1, timestamp: -1}`)를 만들고, 공용 DB에서는 `FLUXGATE_EVENT_CREATE_INDEXES=false`로 끄고 DBA에 요청합니다. UI 환경변수는 `NEXT_PUBLIC_DEFAULT_LOCALE`(기본 `en`)과 `NEXT_PUBLIC_EXTERNAL_DASHBOARD_URL`입니다.

판정이 하나도 없으면 개요 화면에서 **샘플 보기**로 샘플 데이터를 볼 수 있습니다. 샘플은 브라우저 안에서만 만들고 저장하지 않습니다. 모든 화면을 데이터와 함께 보려면 로컬 MongoDB에 데모 데이터(최근 2시간 판정)를 넣으세요:

```bash
docker cp docker/demo-events.js fluxgate-mongo:/tmp/demo-events.js
docker exec fluxgate-mongo mongosh --quiet -u fluxgate -p fluxgate123 --authenticationDatabase admin fluxgate --file /tmp/demo-events.js
```

### 서비스가 처리하지 못하는 한도

서비스는 읽거나 셀 수 없는 규칙이 하나라도 있으면 그 규칙 묶음의 요청을 모두 거부합니다(기본 503). Studio는 이런 규칙이 저장되지 않게 막고, 이미 저장된 규칙은 알려 줍니다.

- **Redis로 셀 수 없을 만큼 큰 토큰 버킷.** 토큰 버킷은 기본 알고리즘입니다. Redis를 쓰는 서비스에서는 허용 횟수와 기간(초)을 곱한 값이 9,007,199,254 이하여야 합니다. 하루 104,249회, 30일 3,474회까지입니다. 더 큰 한도를 만들거나, 고치거나, 가져오거나, 켜면 Admin API가 `TOKEN_BUCKET_TOO_LARGE` 코드와 함께 `400`을 반환합니다. 이런 한도에는 슬라이딩 윈도우나 고정 윈도우를 쓰고, 7일보다 긴 기간에는 고정 윈도우를 씁니다. Redis는 7일 동안 요청이 없으면 토큰 버킷과 슬라이딩 윈도우의 횟수를 잊기 때문입니다. 꺼진 규칙은 큰 한도를 그대로 둘 수 있으므로 규칙을 끄는 것은 언제나 됩니다. Redis 없이 쓰는 서비스에는 이 제한이 없습니다. Redis를 쓰는 서비스가 하나도 없으면 `STUDIO_CHECK_REDIS_LIMITS=false`로 검사를 끕니다.
- **`default`라는 이름으로 저장된 한도가 둘 이상인 규칙.** 이전 버전은 `label` 없이 API로 보낸 한도마다 이 이름을 저장했습니다. 규칙을 다시 저장하면 고쳐집니다.

이런 문제가 있는 규칙은 API 응답의 `problems`에 `UNNAMED_LIMITS`나 `TOKEN_BUCKET_TOO_LARGE`가 들어 있습니다. 콘솔은 규칙 목록 위에 그 규칙과 고치는 방법을 보여 줍니다. 수정하거나 켜고 끄면서 고쳐졌다면 활동 기록에 남습니다. 가져오기는 규칙의 수만 남깁니다. MCP 서버는 서비스가 규칙을 거부하는 이유를 AI 앱에 알려 줍니다.

### API 문서
- Swagger UI: `http://localhost:8090/swagger-ui.html` (`prod` 프로필에서는 비활성화)
- OpenAPI JSON: `http://localhost:8090/api-docs`

OpenAPI 문서는 관리 API 전체 스키마이므로 `/api-docs/**` 는 `ROLE_USER` 또는 `ROLE_ADMIN` 을
요구합니다. `fluxgate.studio.security.public-api-docs` 를 켜면 익명 접근이 허용되며, 기본값은
`false` 이고 `dev` 프로필만 `true` 로 설정합니다.

## 개발

아래 API 명령에는 빠른 시작에서 준비한 별도 저장소를 사용하도록 각 `./mvnw` 명령에
`-Dmaven.repo.local="$FLUXGATE_M2_DIR"`를 추가합니다.


### UI 개발

```bash
cd fluxgate-studio-ui-nextjs

# 타입 체크
npm run typecheck

# 린트
npm run lint

# 포맷
npm run format
```

### API 개발

```bash
cd fluxgate-studio-admin-api

# 컴파일
./mvnw compile

# 테스트
./mvnw test

# 코드 포맷
./mvnw spotless:apply
```

## 프로젝트 구조

```
fluxgate-studio/
├── fluxgate-studio-ui-nextjs/     # Next.js 프론트엔드
│   ├── src/
│   │   ├── app/                   # App Router 페이지
│   │   ├── components/            # 공통 컴포넌트
│   │   ├── lib/                   # API 클라이언트, 인증 설정
│   │   └── modules/admin/         # 관리자 대시보드 모듈
│   └── package.json
│
├── fluxgate-studio-admin-api/     # Spring Boot 백엔드
│   ├── src/main/java/
│   │   └── org/fluxgate/studio/admin/
│   │       ├── config/            # Security, OpenAPI 설정
│   │       ├── controller/        # REST 컨트롤러
│   │       ├── service/           # 비즈니스 로직
│   │       ├── dto/               # 요청/응답 DTO
│   │       └── exception/         # 커스텀 예외
│   └── pom.xml
│
├── fluxgate-studio-mcp/           # AI 앱용 읽기 전용 MCP 서버 (선택)
│   ├── src/main/java/
│   │   └── org/fluxgate/studio/mcp/
│   └── pom.xml
│
├── docker/
│   ├── key-cloak.yml              # Keycloak Docker Compose
│   ├── fluxgate-realm.json        # Keycloak realm 설정
│   └── keycloak-mcp-setup/        # MCP 서버에 필요한 항목을 realm에 추가
│
├── docker-compose.yml             # 전체 스택: Keycloak + MongoDB + Redis + Admin API + UI
└── docker-compose.mcp.yml         # 이 스택에 MCP 서버를 추가
```

## 라이선스

MIT License - 자세한 내용은 [LICENSE](LICENSE)를 참조하세요.

## 관련 프로젝트

- [FluxGate](https://github.com/OpenFluxGate/openfluxgate-core) - 분산 Rate Limiting 엔진
