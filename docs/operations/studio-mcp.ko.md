# Studio MCP 서버 운영

[English](studio-mcp.md)

서버를 운영하는 사람을 위한 문서입니다. 설치와 앱 연결 방법은
[README](../../fluxgate-studio-mcp/README.ko.md)에 있습니다. 앱을 쓰는 사람을 위한 짧은 안내는 콘솔의
**AI 앱 연결 (MCP)** 화면에 있습니다.

- [앱이 연결되지 않을 때](#앱이-연결되지-않을-때)
- [도구가 오류로 답할 때](#도구가-오류로-답할-때)
- [앱이 준비한 변경](#앱이-준비한-변경)
- [로그](#로그)
- [변경이 적용되는 시점](#변경이-적용되는-시점)
- [한도와 메모리](#한도와-메모리)
- [프록시와 게이트웨이](#프록시와-게이트웨이)
- [사내 인증 기관의 인증서](#사내-인증-기관의-인증서)
- [숫자를 읽을 때 알아 둘 점](#숫자를-읽을-때-알아-둘-점)
- [나머지 설정](#나머지-설정)

## 앱이 연결되지 않을 때

도구 결과 대신 아래 응답이 오는 경우입니다. 이 서버의 로그에는 표의 맨 아래 경우와, 없는 도구를 불러서 받은
400만 한 줄로 남습니다. 프록시의 접근 로그에서는 모두 확인할 수 있습니다.

| 상태 | 원인 | 조치 |
|------|------|------|
| 400 | 요청이 프로토콜 규칙에 맞지 않습니다. 어떤 규칙인지 본문에 나옵니다 | 헤더가 맞지 않는다는 문장이면 `MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name` 헤더를 하나 더 붙이는 프록시가 있는지 봅니다. batch에 관한 문장이면 앱이 메시지를 하나씩 보내야 합니다 |
| 400과 HTML 화면 | 요청 헤더가 16KB보다 큽니다. 대개 토큰에 그룹이나 역할이 많이 들어 있어서입니다. nginx는 따로 설정하지 않으면 8KB만 넘어도 이렇게 답합니다 | `fluxgate-mcp-client`에 발급하는 토큰에서 그룹과 역할을 뺍니다. 대개 클라이언트 스코프에 추가한 매퍼가 넣습니다([역할 검사](../../docker/keycloak-mcp-setup/README.ko.md#역할-검사)). nginx에는 `large_client_header_buffers 4 16k`를 지정합니다 |
| 401 | 토큰이 없거나, 만료됐거나, 다른 서버용이거나, 사용자가 로그아웃했습니다 | 만료된 토큰은 앱이 스스로 새로 받습니다. 로그아웃한 뒤에는 사용자가 다시 로그인합니다. Claude Code에서는 `claude mcp login fluxgate`, Codex에서는 `codex mcp login fluxgate`입니다. 계속 반복되면 [다음 절](#401이-반복될-때)을 봅니다 |
| 403 | 토큰에 `studio.read` 스코프가 없거나, 요청을 보낸 웹 페이지가 `STUDIO_MCP_ALLOWED_ORIGINS`에 없습니다 | 다시 로그인하면서 접근을 허용하거나, 웹 페이지를 목록에 넣습니다 |
| 404 | 주소가 틀렸습니다. 예를 들어 `/mcp` 대신 `/mcp/`를 썼거나, 프록시가 `/mcp`가 아닌 경로로 전달한 경우입니다. 본문에 `Method not found`가 있으면 앱이 이 서버에 없는 기능을 요청한 것입니다 | 앱에 넣은 주소나 프록시의 규칙을 고칩니다. `Method not found`이면 고칠 것이 없습니다 |
| 405 | 앱이 이벤트 스트림을 요청했습니다. 이 서버에는 없는 기능입니다 | 앱이 스트림 없이 이어 가므로 할 일이 없습니다 |
| 408 | 앱이 요청 본문을 보내다가 10초 동안 멈췄습니다. 헤더에서 멈추면 응답 없이 연결이 끊깁니다 | 앱과 서버 사이의 연결을 확인합니다 |
| 413 | 요청이 256KB보다 큽니다 | 앱에 꼭 필요하면 `STUDIO_MCP_MAX_REQUEST_BYTES`를 올립니다 |
| 421 | `Host` 헤더의 값이 `STUDIO_MCP_ALLOWED_HOSTS`에 없습니다 | 보낸 그대로 목록에 넣습니다. 포트가 있으면 포트까지 넣습니다. 프록시가 [이 헤더를 그대로 전달하는지](#프록시와-게이트웨이)도 확인합니다 |
| 503과 `Retry-After: 1` | 요청이 한꺼번에 너무 많이 왔습니다 | 저절로 풀립니다. 오래 이어지면 Keycloak이나 Admin API가 느린 것입니다 |
| 503과 `Retry-After: 5` | Keycloak의 서명 키를 받지 못했습니다 | 로그에서 `The signing keys could not be fetched`를 찾습니다. 다시 로그인해도 풀리지 않습니다 |

### 401이 반복될 때

로그인할 때마다 401이 다시 오면 응답의 `WWW-Authenticate` 헤더에 이유가 나옵니다. nginx는 `log_format`에
`$sent_http_www_authenticate`를 넣으면 이 내용을 접근 로그에 남깁니다.

- `The aud claim is not valid`: `STUDIO_MCP_PUBLIC_URL`이 Keycloak 설정 스크립트에 지정한 주소와 다르거나, 앱이 `studio.read`
  스코프를 요청하지 않았습니다. 둘 다 아니라면 realm의 클라이언트 정책 때문에 audience가 없는 경량 액세스
  토큰(lightweight access token)이 발급된 것입니다.
- `The iss claim is not valid`: `KEYCLOAK_ISSUER_URI`가 토큰에 적힌 주소와 다릅니다.
- `The access token is no longer accepted by the authorization server`: 사용자가 로그아웃했습니다. 로그인 직후에 나오면
  `STUDIO_MCP_TOKEN_ENDPOINT`를 지정했는데 Keycloak의 주소가 고정되지 않은 것입니다. Keycloak에 `KC_HOSTNAME`을 지정합니다.

### 앱에서 로그인할 수 없을 때

앱의 메시지나 브라우저 화면을 보면 원인을 알 수 있습니다.

| 보이는 것 | 원인 | 조치 |
|-----------|------|------|
| 앱에 `Refusing to send credentials to non-https token endpoint` | Keycloak의 주소가 `http`로 시작합니다. Claude Code는 `localhost`, `.localhost`로 끝나는 이름, `127.0.0.1`, `::1`에서만 `http`를 허용합니다 | Keycloak에 `https` 주소를 마련합니다. 순서는 표 아래에 있습니다 |
| Claude Code에 `Protected resource ... does not match expected ...`. Codex는 로그인 없이 서버만 추가하고 `codex mcp list`에 `Unsupported`가 나옴 | 앱에 넣은 주소가 `STUDIO_MCP_PUBLIC_URL`과 다릅니다. `localhost`와 `127.0.0.1`도 서로 다른 주소입니다 | 앱에서 서버를 빼고 `STUDIO_MCP_PUBLIC_URL`에 지정한 주소로 다시 추가합니다. 콘솔에서 복사한 명령이라면 먼저 Studio UI의 `STUDIO_MCP_PUBLIC_URL`을 고칩니다 |
| Claude Code에 `JSON Parse error: Unrecognized token '<'`가 나오거나 `codex mcp list`에 `Unsupported`가 나옴 | 로그인할 곳을 알려 주는 문서의 주소에서 웹 페이지가 응답합니다. 이 서버와 Studio 콘솔이 같은 호스트 이름을 쓰는데 프록시가 `/mcp`만 전달할 때 그렇습니다 | 프록시가 `/.well-known/oauth-protected-resource`도 이 서버로 전달하게 합니다 |
| Claude Code에 `ECONNREFUSED`나 `ENOTFOUND`와 함께 `Failed to connect`가 나오거나 `codex mcp list`에 `Unknown`이 나옴 | 사용자의 컴퓨터에서 이 서버에 접속할 수 없습니다 | 주소, VPN, 방화벽을 확인합니다 |
| 로그인하다가 `access_denied` | Keycloak이 접근을 허용할지 물었을 때 사용자가 `No`를 눌렀습니다 | 다시 로그인해 `Yes`를 누릅니다 |
| 앱에 `Dynamic Client Registration rejected`나 `Dynamic registration failed` | 앱에 클라이언트 ID를 넣지 않았습니다 | 앱에서 서버를 빼고 클라이언트 ID를 넣어 다시 추가합니다. 명령은 [README](../../fluxgate-studio-mcp/README.ko.md#ai-앱-연결)에 있습니다 |
| Keycloak 화면에 `Client not found` | realm에 클라이언트 `fluxgate-mcp-client`가 없습니다 | [Keycloak 설정 스크립트](../../docker/keycloak-mcp-setup/README.ko.md)를 실행합니다. 로컬 Compose 스택이면 두 파일을 모두 지정해 다시 시작합니다 |
| 브라우저에 이 서버의 `/authorize`가 열림 | 로그인할 곳을 알려 주는 문서를 앱이 읽지 못했거나, 앱에 넣은 주소가 `STUDIO_MCP_PUBLIC_URL`과 다릅니다 | 401 응답의 `resource_metadata`에 적힌 주소를 엽니다. 열리지 않으면 프록시에서 그 주소를 전달하는 규칙을 고칩니다. 열리면 앱에 넣은 주소를 고칩니다. 콘솔에서 복사한 명령이라면 Studio UI의 값도 고칩니다 |
| 브라우저에 Keycloak의 `/authorize`가 열리거나, 앱에 `none published usable metadata`가 나옴 | `KEYCLOAK_ISSUER_URI`의 realm이 틀렸거나 빠졌습니다 | 값을 고칩니다 |
| 브라우저에 열리지 않는 주소가 나오거나, 앱이 어떤 주소에 접속할 수 없다고 함 | 사용자의 컴퓨터에서 Keycloak의 주소에 접속할 수 없습니다. `KEYCLOAK_ISSUER_URI`에 지정한 주소이고, Keycloak에 `KC_HOSTNAME`을 지정했다면 그 주소입니다 | 사용자의 컴퓨터에서 열리는 주소로 바꿉니다 |

`https` 주소는 이렇게 마련합니다. 프록시가 제공하는 `https` 주소를 Keycloak의 `KC_HOSTNAME`에 지정합니다. 그때부터
토큰에 새 주소가 적히므로 이 서버와 Admin API의 `KEYCLOAK_ISSUER_URI`, Studio UI의 `KEYCLOAK_ISSUER`도 realm의 새 주소로
바꿉니다. 앱은 예전 주소를 기억하므로 `claude mcp logout fluxgate`를 한 번 실행한 뒤 다시 로그인합니다.

Claude Code는 브라우저에서 로그인이 끝난 뒤에 `http` 주소를 거절합니다. 그래서 이때도 브라우저에는 로그인에 성공했다는
화면이 나옵니다.

## 도구가 오류로 답할 때

HTTP 상태는 200이고, 앱은 코드와 문장을 받습니다.

| 코드 | 원인 | 조치 |
|------|------|------|
| `invalid_argument` | 앱이 허용되지 않는 값을 보냈습니다. 어떤 인자인지, 또는 왜 안 되는지 문장에 나옵니다 | 앱이 고쳐서 다시 부르므로 할 일이 없습니다 |
| `access_denied` | 조회자에게 메뉴가 꺼져 있거나 계정에 `user` 역할이 없습니다 | Studio의 역할별 메뉴와 Keycloak의 역할을 확인합니다 |
| `not_found`, `not_published`, `ambiguous_rule` | 규칙이나 정책이 없거나, 같은 규칙 ID가 여러 규칙 묶음에 있습니다 | 앱이 고쳐서 다시 부르므로 할 일이 없습니다 |
| `rate_limited` | 1분 동안 허용된 횟수보다 많이 불렀습니다 | 답에 적힌 시간만큼 기다리거나 `STUDIO_MCP_CALLS_PER_MINUTE`를 올립니다 |
| `backend_unavailable` | Keycloak이나 Admin API 또는 그 데이터베이스가 제때 답하지 않았거나, 중간의 프록시가 거절했습니다 | 로그에서 `WARN` 줄을 찾습니다. `WARN` 줄이 없고 호출 줄에 `upstreamStatus=503`이 있으면 Admin API가 직접 거절한 것입니다. 표 아래의 설명을 봅니다 |
| `backend_error` | 설정이 잘못됐거나, Admin API의 응답을 쓸 수 없거나, 결과가 너무 큽니다 | 한도가 작아서 생긴 오류면 문장에 그렇게 나옵니다. 아니면 로그에서 `ERROR`와 `WARN` 줄을 찾습니다 |

Admin API가 직접 거절했다면 대개 Admin API의 로그에 이유가 나옵니다. `fluxgate_list_rule_sets`와 `fluxgate_get_traffic`에서는
대부분 트래픽 집계를 아직 준비하는 중입니다. Admin API를 시작한 직후와 오래된 기간을 처음 물었을 때 그렇습니다. 하루치를
준비하는 데 1분에서 4분쯤 걸리므로, 몇 분 뒤에 다시 물어봅니다. 변경을 준비하는 두 도구는 게시된 정책도 확인합니다.
MongoDB 권한을 컬렉션별로 부여한다면, Admin API의 계정에 `<rule-collection>_policies`와 `<rule-collection>_revisions`의
`find` 권한이 필요합니다.

## 앱이 준비한 변경

`STUDIO_CONSOLE_URL`을 지정하면 [도구가 두 개](../../fluxgate-studio-mcp/README.ko.md#규칙-바꾸기) 늘어납니다. 두 도구는
규칙을 읽고, 바꿀 내용이 담긴 콘솔 주소를 만듭니다. 서버는 저장하지 않고 사본도 남기지 않습니다. 켜고 끄는 방법은
[운영 중인 환경에 추가](../../fluxgate-studio-mcp/README.ko.md#운영-중인-환경에-추가)의 8단계에 있습니다.

콘솔은 주소를 검사한 뒤에 변경을 보여 줍니다. 변경 대신 안내가 나올 때는 다음과 같습니다.

| 콘솔의 안내 | 원인 | 조치 |
|-------------|------|------|
| 준비된 변경을 열지 않음 | Studio UI에 `STUDIO_CONSOLE_URL`이 없습니다 | 이 서버와 같은 값을 UI에 지정하고 다시 시작합니다 |
| 값이 이 콘솔의 주소가 아니라서 열 수 없음 | 값에 경로가 있거나, 주소가 아니거나, `https` 대신 `http`로 적었거나, UI의 `NEXTAUTH_URL`과 호스트나 포트가 다릅니다 | UI와 이 서버의 값을 고칩니다 |
| 주소에 담긴 변경을 읽을 수 없음 | 주소를 복사하거나 보내는 중에 일부가 빠졌거나 누군가 고쳤습니다 | 전체 주소를 다시 복사하거나 앱에 새 주소를 부탁합니다 |
| 주소를 만든 뒤에 규칙이 바뀜 | 그 사이에 누군가 규칙을 저장했습니다 | 앱에 새 주소를 부탁합니다 |
| 화면을 연 뒤에 아래 내용이 달라짐 | 화면을 연 뒤에 누군가 다른 규칙을 저장했거나 정책을 게시했습니다. 이번에는 정책이 있는지 확인하지 못했을 때도 나옵니다 | 달라진 내용을 읽고 저장합니다 |
| 규칙에 콘솔이 다루기에 너무 큰 숫자가 있음 | 규칙의 한도에 9007199254740991보다 큰 횟수가 있습니다. 브라우저는 이런 숫자를 반올림합니다 | Admin API로 규칙을 바꿉니다. 켜고 끄는 것은 규칙 목록에서 할 수 있습니다 |
| 페이지가 없음 | Studio UI가 이 서버보다 오래된 버전입니다 | UI를 업데이트합니다 |

콘솔이 보여 준 변경을 Admin API가 거절할 때도 있습니다. `cannot remove or rename an extended band`는 그 한도가 SDK로
저장됐고 Studio가 모르는 설정을 담고 있다는 뜻입니다. 횟수를 바꾸거나 규칙을 끌 수는 있지만, 한도를 없애는 일은 그 한도를
저장한 쪽에서만 할 수 있습니다.

이 서버의 로그에는 부탁한 계정과 규칙이 남고, 한도는 `limits=array`로만 남습니다. 저장한 관리자와 바뀐 내용은 Studio의
활동 기록에 남습니다.

AI 앱에 관리자의 토큰이나, 관리자 토큰으로 Admin API를 부르는 도구를 주면 안 됩니다. 앱이 아무에게도 묻지 않고 규칙을
저장할 수 있게 됩니다.

## 로그

### 도구 호출

도구 호출 하나가 한 줄입니다. 호출이 끝날 때 남깁니다.

```
tool=fluxgate_get_rule subject="0c5e2a4e-6f0b-4c55-9d0e-3b1f7f0a9c21" client="fluxgate-mcp-client" generation=modern outcome=ok upstreamStatus=200 durationMs=14 resultBytes=597 arguments={ruleId="checkout-api-per-user", ruleSetId="checkout-api"}
```

| 항목 | 뜻 |
|------|----|
| `tool` | 도구 이름. 이 서버에 없는 도구면 `unknown` |
| `subject` | Keycloak의 계정 ID |
| `client` | 앱의 클라이언트 ID |
| `generation` | 2026-07-28 규격은 `modern`, 2025년 규격은 `legacy` |
| `outcome` | `ok`, 위 표의 코드, `unknown_tool` 가운데 하나 |
| `upstreamStatus` | Admin API의 HTTP 상태. Admin API를 부르지 않았거나 답이 없었으면 이 항목이 없습니다 |
| `arguments` | 호출 인자. 문자열은 64자까지만 남깁니다. 도구가 모르는 인자는 `unknown=2`처럼 개수만 남깁니다. 없는 도구를 부른 경우에는 앱이 요청한 이름이 들어갑니다 |

토큰이나 앱에서 온 문자열은 따옴표로 감싸고, 그 안의 따옴표는 `\u0022`로 바꿔 적습니다. 그래서 앱이 무엇을 보내더라도 아래
정규식 하나로 모든 항목을 읽을 수 있습니다: `(\w+)=("[^"]*"|[^\s",{}]+)`

도구 목록 조회와 프로토콜에 맞지 않는 요청은 로그를 남기지 않습니다. 2026-07-28 규격 앱이 없는 도구를 부르면 400으로
답하면서 호출 줄도 남깁니다. 2025년 규격 앱이 연결하면 MCP 라이브러리가 `Client initialize request` 한 줄을 남깁니다. 이
줄의 따옴표 안에 있는 내용은 앱이 보낸 것이며 검증된 값이 아닙니다.

로그 수집기로 보낼 때는 `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`를 지정합니다. 그러면 한 줄이 JSON 문서 하나가 됩니다.

### 경고와 오류

| 수준 | 문장 | 조치 |
|------|------|------|
| ERROR | `Token exchange is not set up correctly` | 같은 줄에 이유가 나옵니다. 이 서버의 비밀값과 공개 주소로 [Keycloak 설정 스크립트](../../docker/keycloak-mcp-setup/README.ko.md)를 다시 실행합니다 |
| ERROR | `The Admin API refused the exchanged token` | Admin API와 이 서버의 `KEYCLOAK_ISSUER_URI`가 같은 realm인지, Admin API의 `STUDIO_JWT_AUDIENCE`가 이 서버의 `STUDIO_MCP_UPSTREAM_AUDIENCE`와 같은지 확인합니다 |
| ERROR | `The call ... to the Admin API failed` | 응답이 HTTP 규칙에 맞지 않습니다. Admin API와 중간의 프록시를 확인합니다 |
| ERROR | `failed in a way this server did not expect` | 버그일 가능성이 높습니다. 아래에 이어지는 줄과 함께 알려 주세요 |
| WARN | `Token exchange is not available` | Keycloak이 느리거나 멈췄거나, 앞의 프록시가 거절했습니다. 같은 줄에 상태나 원인이 나옵니다. 원인의 뜻은 표 아래의 목록에 있습니다 |
| WARN | `The signing keys could not be fetched` | Keycloak과 `KEYCLOAK_JWK_SET_URI`를 확인합니다. 같은 줄에 상태나 원인이 나오고, 이미 받은 키를 계속 쓰는지도 나옵니다. 원인의 뜻은 표 아래의 목록에 있습니다 |
| WARN | `is plain http and not on this machine` | 시작할 때 주소마다 한 번 나옵니다. `STUDIO_MCP_PUBLIC_URL`이면 서버 앞에 HTTPS를 제공하는 프록시를 둡니다. `KEYCLOAK_ISSUER_URI`이면 앱이 로그인하는 주소이므로 Keycloak에 `https` 주소를 마련합니다 |
| WARN | `The Admin API gave no answer in time` | 줄 끝에 원인이 나옵니다. 뜻은 표 아래의 목록에 있습니다 |
| WARN | `The Admin API answered ... with the status` | Admin API의 로그를 봅니다. 상태가 301에서 308 사이면 대개 프록시가 다른 주소로 돌린 것이므로 `STUDIO_ADMIN_API_URL`을 확인합니다 |
| WARN | `A proxy in front of the Admin API answered` | 프록시와 `STUDIO_ADMIN_API_URL`을 확인합니다 |
| WARN | `The web server of the Admin API or a proxy in front of it refused` | Admin API용 토큰이 너무 길 가능성이 큽니다. Admin API는 요청 헤더를 8KB까지만 받습니다. 사용자의 그룹을 모든 토큰에 넣는 매퍼가 있는지 [역할 검사](../../docker/keycloak-mcp-setup/README.ko.md#역할-검사)를 보고 확인합니다 |
| WARN | `with a body that is not JSON` | 그 주소에서 웹 페이지처럼 Admin API가 아닌 응답이 왔습니다. `STUDIO_ADMIN_API_URL`과 중간의 프록시를 확인합니다 |
| WARN | `with a body above the size limit` | `STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES`와 메모리를 함께 올립니다 |
| WARN | `No place became free in time for the large answer` | 메모리를 늘립니다 |
| WARN | `has no usable field`, `no usable fingerprint` | Studio와 이 서버의 버전이 서로 맞지 않습니다 |
| WARN | `Client requested unsupported protocol version` | 앱이 동작하면 할 일이 없습니다. 이 서버가 모르는 규격을 앱이 요청해서 서버가 다른 규격을 제안했습니다 |

이 서버가 Keycloak이나 Admin API에 연결하지 못하면 같은 줄에 원인이 나옵니다. 자주 나오는 원인은 다음과 같습니다.

- `UnresolvedAddressException`: 주소의 이름을 찾을 수 없습니다. Docker에서는 그 이름의 컨테이너가 멈췄거나 이 서버가 같은
  네트워크에 없을 때 나옵니다.
- `HttpConnectTimeoutException`: 그 주소에서 응답이 없습니다. 컨테이너가 멈춘 뒤 30초 동안에도 나옵니다.
- `ConnectException`: 그 주소에서 실행 중인 것이 없습니다.
- `SunCertPathBuilderException`: Java가 [인증서를 발급한 기관](#사내-인증-기관의-인증서)을 모릅니다.
- `CertificateException`: 주소의 호스트 이름이 인증서의 이름과 다릅니다.
- `CertificateExpiredException`: 인증서가 만료됐습니다.
- `SSLException`: 주소는 `https`로 시작하지만 그 포트에서는 `http`로만 통신합니다.
- `HttpTimeoutException`: 상대 서버나 네트워크가 너무 느립니다. Admin API는 데이터베이스가 멈췄을 때도 이렇게 느려집니다.

표에 있는 줄에는 토큰, 비밀값, 결과 내용이 들어가지 않습니다. 서버가 실행 중일 때 표에 없는 `ERROR` 줄이 나오면 버그일 가능성이
높습니다. 아래에 이어지는 줄과 함께 알려 주세요.

### 토큰이 찍히는 로그 수준

- `org.apache.coyote`나 루트 로거를 `TRACE`로 바꾸면 사용자의 토큰이 찍힙니다.
- `io.modelcontextprotocol`을 `DEBUG`로 바꾸면 인자 전체가 찍힙니다.
- [application.yml](../../fluxgate-studio-mcp/src/main/resources/application.yml)은 로거 여덟 개를 `WARN`, `ERROR`, `OFF`
  가운데 하나로 고정해 둡니다. 그중 절반은 더 자세히 남기면 토큰이나, 로그인하지 않은 사람이 보낸 내용이 찍힐 수 있습니다.
  패키지 전체에 지정한 수준은 이 로거들에 적용되지 않습니다. 이 값들은 그대로 둡니다.

## 변경이 적용되는 시점

| 변경 | 적용되는 때 |
|------|-------------|
| 사용자가 Keycloak에서 로그아웃하거나 관리자가 세션을 끝냄 | 늦어도 30초 뒤. `STUDIO_MCP_TOKEN_CACHE_SECONDS`에 지정한 시간입니다 |
| 사용자가 Keycloak 계정 화면에서 앱의 접근을 없애거나(`Applications`의 `Remove access`), 관리자가 Keycloak 콘솔에서 없앰(`Users`에서 사용자를 고르고 `Consents`의 `Revoke`) | 늦어도 30초 뒤. 다음에 로그인할 때 허용할지 다시 묻습니다 |
| 계정에 `user` 역할을 주거나 뺌 | 늦어도 30초 뒤 |
| Studio에서 메뉴를 켜거나 끔 | 다음 호출부터 |
| `STUDIO_CONSOLE_URL`을 지정하거나 뺌 | 이 서버를 다시 시작한 뒤. 열려 있는 앱은 앱도 다시 시작해야 알아챕니다 |
| Keycloak이 새 키로 서명 | 바로. 늦어도 5초 뒤 |
| Keycloak에서 키를 없앰 | 그 키로 서명한 토큰은 늦어도 30초 뒤에 거절됩니다. Keycloak이 더는 교환해 주지 않기 때문입니다 |

로컬 Compose 스택의 `user`와 `admin` 계정은 계정 화면을 열 수 없습니다. 이 두 계정에서는 관리자가 Keycloak 콘솔에서 앱의
접근을 없애야 합니다.

## 한도와 메모리

자리가 없으면 서버가 요청을 거절합니다. 앱 하나에서 요청이 몰려도 다른 사용자까지 막히지 않게 하기 위해서입니다.

| 한도 | 값 | 바꾸는 변수 |
|------|----|-------------|
| 동시에 처리하는 토큰 있는 요청 | 200개. 넘으면 503 | 바꿀 수 없음 |
| 열린 연결 | 2000개. 넘으면 기다림 | `SERVER_TOMCAT_MAXCONNECTIONS` |
| 요청 헤더 | 16KB | `SERVER_MAXHTTPREQUESTHEADERSIZE` |
| 요청 본문 | 256KB | `STUDIO_MCP_MAX_REQUEST_BYTES` |
| 요청을 받거나 응답을 보내는 중에 멈춘 시간 | 10초 | `SERVER_TOMCAT_CONNECTIONTIMEOUT` |
| 한 연결에서 다음 요청을 기다리는 시간 | 60초 | `SERVER_TOMCAT_KEEPALIVETIMEOUT` |
| Admin API의 응답 | 8MB | `STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES` |

이 한도는 모든 클라이언트를 합쳐서 셉니다. 한 클라이언트가 연결 2000개를 열면 다른 클라이언트는 들어오지 못하므로, 클라이언트별
연결 수는 프록시에서 제한합니다.

**메모리.** 이미지는 컨테이너 메모리의 절반을 Java 힙으로 씁니다. 128KB가 넘는 Admin API 응답은 차례를 기다립니다. 동시에 읽는
응답은 힙의 8분의 1까지, 동시에 파싱하는 응답은 4분의 1까지 쓸 수 있습니다. 768MB에서는 각각 5개와 1개, 2GB에서는 15개와 5개
정도입니다. 로그에 `No place became free in time for the large answer`가 나오면 메모리를 늘립니다. 응답 크기 한도를 올릴 때는
메모리도 같은 비율로 늘립니다.

힙이 모자라면 서버는 종료 코드 3으로 끝나고, 로그의 마지막 줄은
`Terminating due to java.lang.OutOfMemoryError: Java heap space`입니다. 이때도 메모리를 늘립니다.

## 프록시와 게이트웨이

- `/mcp`, 그리고 `/.well-known/oauth-protected-resource`로 시작하는 주소를 전달합니다.
- 공개 주소의 경로가 다르면, 예를 들어 `https://example.com/studio/mcp`라면 규칙이 두 개 필요합니다.
  - `/studio/mcp`는 `/mcp`로 바꿔 전달합니다.
  - `/.well-known/oauth-protected-resource/studio/mcp`는 그대로 전달합니다. 로그인할 곳을 알려 주는 문서는 이때도 호스트의
    맨 위 경로에 있습니다.
- 호스트의 맨 위 경로에 규칙을 넣을 수 없으면 `STUDIO_MCP_RESOURCE_METADATA_URL`에
  `https://example.com/studio/.well-known/oauth-protected-resource`처럼 자기 경로 아래의 주소를 지정합니다. 그 경로는
  `/.well-known/oauth-protected-resource`로 바꿔 전달합니다.
- 컨테이너로 실행하는 프록시는 `127.0.0.1:8091`로 접속할 수 없습니다. 프록시를 이 서버와 같은 Docker 네트워크에 두고
  `fluxgate-studio-mcp:8091`로 전달합니다. 이 이름은 Compose가 만든 네트워크나 `docker network create`로 만든
  네트워크에서만 쓸 수 있고, Docker의 기본 네트워크에서는 쓸 수 없습니다. `--network` 줄을 빼고 실행했다면 네트워크를
  하나 만들어 두 컨테이너를 모두 그 안에서 실행합니다.
- 서버는 `X-Forwarded-*` 헤더를 읽지 않습니다. 공개 주소는 `STUDIO_MCP_PUBLIC_URL`에서만 가져옵니다.
- `STUDIO_MCP_ALLOWED_HOSTS`를 쓰면 프록시가 앱의 `Host` 헤더를 그대로 전달해야 합니다. nginx는
  `proxy_set_header Host $http_host;`를 넣지 않으면 `proxy_pass`에 적힌 이름을 대신 보냅니다.
- Keycloak과 Admin API가 모두 느리면 응답에 30초쯤 걸릴 수 있습니다. 프록시에서 흔히 쓰는 60초 제한이면 충분합니다.
- 게이트웨이에서 `Mcp-Method`와 `Mcp-Name` 헤더를 보고 요청을 허용하거나 막아도 됩니다. 헤더가 본문과 다른 요청은 서버가
  거절하기 때문입니다. 2025년 규격 앱은 이 헤더를 보내지 않으므로, 헤더가 없는 요청을 어떻게 할지도 정해야 합니다.
- 헬스 체크는 서버에 직접 `GET /actuator/health`로 합니다. `HEAD`와 `OPTIONS`에는 401로 답합니다. `Authorization` 헤더는 넣지
  않습니다. 넣으면 자리 200개 가운데 하나를 차지합니다.

### nginx 설정 예

아래 설정이면 충분합니다. `limit_conn_zone` 줄은 `http` 블록에 넣습니다.

```nginx
limit_conn_zone $binary_remote_addr zone=mcp_clients:10m;

server {
    listen 443 ssl;
    server_name mcp.example.com;
    ssl_certificate     /etc/nginx/certs/server.crt;
    ssl_certificate_key /etc/nginx/certs/server.key;

    # 이 줄이 없으면 nginx는 헤더 한 줄을 8KB까지만 받습니다.
    large_client_header_buffers 4 16k;
    # 한 주소에서 동시에 보낸 요청이 20개를 넘으면 429로 답합니다.
    limit_conn mcp_clients 20;
    limit_conn_status 429;

    location = /mcp {
        proxy_pass http://127.0.0.1:8091;
    }
    location /.well-known/oauth-protected-resource {
        proxy_pass http://127.0.0.1:8091;
    }
    location / {
        return 404;
    }
}
```

공개 주소가 `https://example.com/studio/mcp`이면 `example.com`의 `server` 블록에 아래 줄을 넣습니다. `limit_conn_zone` 줄은
그대로 필요합니다.

```nginx
    large_client_header_buffers 4 16k;

    location = /studio/mcp {
        limit_conn mcp_clients 20;
        limit_conn_status 429;
        proxy_pass http://127.0.0.1:8091/mcp;
    }
    location = /.well-known/oauth-protected-resource/studio/mcp {
        proxy_pass http://127.0.0.1:8091;
    }
```

같은 주소를 함께 쓰는 사람들은 한도 20을 나눠 씁니다. 접근 로그에 429가 보이면 값을 올립니다.

## 사내 인증 기관의 인증서

Java는 공인 인증 기관(CA)만 신뢰합니다. Keycloak이나 Admin API의 인증서를 사내 CA가 발급했다면 서버가 연결을 거절합니다. 이
CA의 인증서를 신뢰 저장소(trust store)에 넣습니다. `keytool`은 Java에 들어 있습니다.

```bash
keytool -importcert -noprompt -alias company -file company-ca.crt \
  -keystore truststore.p12 -storetype PKCS12 -storepass changeit
```

그다음 이 서버를 실행하는 `docker run` 명령에 두 줄을 더합니다.
[Keycloak 설정 스크립트](../../docker/keycloak-mcp-setup/README.ko.md)의 명령에도 같은 두 줄을 넣습니다.

```bash
  -v "$PWD/truststore.p12:/truststore.p12:ro" \
  -e JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit" \
```

컨테이너가 root로 실행되지 않으므로 이 파일은 모든 사용자가 읽을 수 있어야 합니다. 읽지 못해도 Java는 알려 주지 않습니다.
이때 로그는 신뢰 저장소가 없을 때와 똑같습니다. 신뢰 저장소는 공인 인증 기관 목록을 대신하므로 필요한 기관을 모두 넣어야
합니다. 이 옵션에 `JAVA_OPTS`를 쓰면 안 됩니다. 이미지의 메모리 설정이 들어 있어서, 직접 지정하면 그 설정이 없어집니다.

## 숫자를 읽을 때 알아 둘 점

- 서비스가 기록한 판정만 셉니다. 스타터를 쓰는 서비스는 `fluxgate.mongo.event-collection`을 지정해야 기록하고, Envoy 판정
  서비스는 기본으로 기록합니다. 허용 목록과 차단 목록으로 정해진 판정은 기록되지 않습니다.
- 규칙의 키 기준이 되는 값(예: 사용자 ID)이 없는 요청도 차단으로 집계될 수 있습니다. 서비스가 그런 요청을 거절하도록 설정됐을
  때입니다(`fluxgate.ratelimit.missing-key-behavior=REJECT`, Envoy 판정 서비스의 기본값). 순위에는 사용자 ID가 없는 요청이
  나오지 않습니다.
- 결과 하나에는 규칙 묶음 100개, 페이지마다 규칙 100개, 순위 50건, 게시 이력 20건, 규칙마다 태그 32개와 종류별 조건 32개까지
  들어갑니다. 빠진 것이 있으면 결과에 표시됩니다.
- 게시된 정책의 규칙이 결과 하나에 다 들어가지 않으면 앞부분만 보입니다. 다음 페이지는 없습니다. 이런 경우에는
  `STUDIO_MCP_MAX_RESULT_BYTES`를 올립니다.
- 도구는 달력 기준 한도를 FluxGate의 Redis 리미터가 세는 방식으로 설명합니다. 달력으로 세고 `windowSeconds`는 쓰지 않습니다.
  인메모리 리미터는 반대로 `windowSeconds`를 쓰고 달력 기준은 무시합니다.
- ID가 `export`인 규칙은 목록에 나오고 시뮬레이션도 되지만 ID로 조회할 수는 없습니다.
- Admin API를 `STUDIO_LIVE_ENABLED=false`로 실행하면 순위에 지문이 나오지 않습니다. Admin API의
  `STUDIO_LIVE_FINGERPRINT_SECRET`을 바꾸면 모든 지문이 달라집니다.

## 나머지 설정

자주 쓰는 설정은 [README](../../fluxgate-studio-mcp/README.ko.md#설정)에 있고, 여기에는 나머지를 적습니다. 단위 없이 숫자만 적으면
초로 읽습니다. 제한 시간은 60초까지 지정할 수 있습니다.

| 변수 | 기본값 | 의미 |
|------|--------|------|
| `STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT` | `2s` | Admin API에 연결할 때의 제한 시간 |
| `STUDIO_MCP_UPSTREAM_TIMEOUT` | `8s` | Admin API 호출 한 번의 제한 시간 |
| `STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES` | `8388608` | 읽을 수 있는 Admin API 응답의 최대 크기 |
| `STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT` | `2s` | Keycloak에 연결할 때의 제한 시간 |
| `STUDIO_MCP_EXCHANGE_READ_TIMEOUT` | `3s` | Keycloak의 응답을 기다리는 제한 시간 |
| `STUDIO_MCP_MAX_REQUEST_BYTES` | `262144` | 읽을 수 있는 요청의 최대 크기. 1024 이상이어야 합니다. 2MB보다 크게 잡으면 메모리도 늘려야 합니다 |
| `STUDIO_MCP_CLOCK_SKEW` | `10s` | Keycloak과 이 서버의 시계 차이를 어디까지 받아 줄지 정합니다. 5분까지 지정합니다 |
| `STUDIO_MCP_RESOURCE_METADATA_URL` | 공개 주소에서 계산 | 앱에 로그인할 곳을 알려 주는 문서의 주소. 401 응답에 적힙니다 |
| `STUDIO_MCP_CLIENT_ID` | `fluxgate-studio-mcp` | Keycloak에 등록한 이 서버의 클라이언트 |
| `STUDIO_MCP_REQUIRED_SCOPE` | `studio.read` | 앱에 필요한 스코프 |
| `STUDIO_MCP_UPSTREAM_AUDIENCE` | `fluxgate-studio-admin-api` | Admin API용 토큰의 audience |
| `STUDIO_MCP_UPSTREAM_ALLOWED_ROLES` | `user` | Admin API용 토큰에 들어 있어도 되는 realm 역할. 다른 역할이 있는 토큰은 쓰지 않습니다. `admin`은 넣으면 안 됩니다 |
