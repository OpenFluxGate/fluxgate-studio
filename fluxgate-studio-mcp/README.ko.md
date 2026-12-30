# FluxGate Studio MCP 서버

[English](README.md)

Claude Code, Codex 같은 AI 앱이 FluxGate Studio의 규칙, 게시된 정책, 트래픽 집계를 읽을 수 있게 합니다. 사용자는
자신의 Studio 계정으로 로그인합니다. 이 서버는 아무것도 바꾸지 않습니다. 기능을 켜면 앱이
[규칙 변경을 준비](#규칙-바꾸기)할 수도 있습니다. 준비된 변경은 관리자가 Studio에서 확인하고 저장합니다.

MCP(Model Context Protocol)는 AI 앱이 다른 시스템의 도구를 불러 쓸 때 따르는 공개 규격입니다. 이 서버는 2026-07-28
규격을 HTTP로 지원합니다. 2025년 규격을 쓰는 앱도 같은 주소로 연결됩니다.

## AI 앱에 물어볼 수 있는 것

알맞은 도구는 앱이 고르므로 궁금한 것을 그대로 물어보면 됩니다.

- "지난 1시간 동안 요청을 가장 많이 막은 규칙 묶음은?"
- "`checkout-api`의 게시된 정책이 저장된 규칙과 다른가?"
- "10초에 요청 500건이 오면 `login-per-ip` 규칙을 통과하나?"

앱은 Studio의 숫자를 받지만, 직접 합산하거나 설명하다가 틀릴 수 있습니다. 시각은 UTC로 받으므로 앱이 말하는 날짜가
한국 날짜와 하루 다를 수도 있습니다. 답을 근거로 조치하기 전에 Studio에서 확인합니다.

| 도구 | 알려 주는 것 |
|------|-------------|
| `fluxgate_get_access` | 로그인한 사람이 쓸 수 있는 Studio 메뉴와 도구 |
| `fluxgate_list_rule_sets` | 기간 안의 규칙 묶음별 전체 판정과 차단 건수 |
| `fluxgate_list_rules` | Studio에 저장된 규칙 목록. 한 번에 한 페이지씩 보여 줍니다 |
| `fluxgate_get_rule` | 저장된 규칙 하나 |
| `fluxgate_simulate_rule` | 한꺼번에 몰린 요청이 저장된 규칙을 통과할지 계산 |
| `fluxgate_get_traffic` | 시간대별 허용과 차단 건수 |
| `fluxgate_list_top_rejected` | 많이 차단된 대상. 식별자 대신 지문으로 표시 |
| `fluxgate_get_published_policy` | 규칙 묶음에서 가장 최근에 게시된 정책 |
| `fluxgate_list_policy_history` | 규칙 묶음의 게시 이력. 최근 것부터 보여 줍니다 |

한 번에 볼 수 있는 기간은 최대 24시간입니다. FluxGate는 따로 바꾸지 않으면 30일이 지난 판정을 지우므로 그보다 오래된
기간은 0으로 나옵니다.

시뮬레이션은 Studio 화면과 똑같이 규칙의 모든 한도를 가득 찬 토큰 버킷으로 계산하며, 실제 카운터는 보지 않습니다. 그래서
슬라이딩 윈도우와 고정 윈도우 한도에서는 근사값이고, 달력 기준 한도에는 맞지 않습니다. 통과한다고 나온 요청이 실제로는
차단될 수 있습니다.

### 실제로 적용되는 한도

저장된 규칙과 게시된 정책은 서로 다를 수 있습니다. 어느 쪽이 적용되는지는 서비스에 따라 다릅니다.

- FluxGate Spring Boot 스타터와 MongoDB를 쓰는 서비스는 저장된 규칙 중 켜져 있는 것을 적용합니다. 게시된 정책은 읽지
  않습니다.
- FluxGate의 Envoy 판정 서비스는 `fluxgate.envoy.published-policies`가 `true`이면 가장 최근에 게시된 정책을 적용합니다.
  기본값이 `true`입니다.

정책은 Studio 화면이 아니라 Admin API의 [게시 API](../deploy/README.md#publication-api)로 게시합니다.

이 서버는 서비스가 어느 쪽인지 알 수 없습니다. 그래서 구분이 필요하면 사용자에게 물어보라고 AI 앱에 안내합니다.

[서비스가 처리하지 못하는 규칙](../README.ko.md#서비스가-처리하지-못하는-한도)이 저장되어 있으면 서비스는 그 규칙 묶음의
요청을 모두 거부합니다. 앱은 이런 규칙을 받을 때 그 이유와 관리자가 고치는 방법도 함께 받습니다.

### 돌려주지 않는 것

- 서비스를 호출한 사람의 이름, 사용자 ID, 키, IP 주소. 순위에는 그 대신 지문이 나옵니다. 지문은 한 규칙 묶음 안에서
  같은 사용자에게 늘 같은 코드입니다.
- 허용 목록과 차단 목록, 규칙 조건에 적힌 헤더 값, 정책을 게시한 사람, 활동 기록, 키 조회 결과

서버가 돌려준 내용은 AI 앱으로 가고, 앱은 대개 이를 AI 모델을 운영하는 회사로 보냅니다. 규칙과 트래픽 집계를 그렇게
보내도 되는지 먼저 확인합니다.

규칙 이름, 한도 이름, 태그는 운영자가 쓴 그대로 돌려줍니다. 앱이 요청하면 규칙에 자유롭게 적은 속성도 돌려줍니다. `user`
역할이 있는 사람은 누구나 이 내용을 읽을 수 있으므로 연락처나 비밀값을 적어 두면 안 됩니다. 제어 문자와 보이지 않는
문자는 뺍니다.

## 규칙 바꾸기

Studio 관리자가 이 기능을 켜 두었다면 규칙을 바꿔 달라고 부탁할 수도 있습니다.

- "`login-api`의 `login-per-ip` 한도를 1분 20회로 올려 줘."
- "`login-api`에 사용자마다 1시간에 100회까지 허용하는 규칙을 추가해 줘."
- "`login-api`의 `login-per-ip` 규칙을 꺼 줘."

앱은 저장하지 못합니다. 대신 Studio 콘솔의 주소를 답합니다. 바꿀 내용은 모두 이 주소에 들어 있습니다. 주소를 열면 지금
값과 바뀔 값, 같은 묶음에 켜져 있는 다른 규칙, 저장하면 함께 일어나는 일이 나옵니다. 관리자가 확인하고 거기서 저장합니다.
조회자는 내용을 보고 주소를 관리자에게 보낼 수 있습니다. 이렇게 저장한 변경은 활동 기록에 표시됩니다.

| 도구 | 준비하는 것 |
|------|-------------|
| `fluxgate_prepare_rule_change` | 저장된 규칙의 한도 추가, 변경, 삭제와 이름 변경, 켜고 끄기 |
| `fluxgate_prepare_new_rule` | 새 규칙 |

규칙 삭제와 정책 게시는 할 수 없습니다. 달력의 하루, 주, 달을 기준으로 하는 한도, 특정 경로나 헤더에만 적용되는 규칙도
만들 수 없습니다. 달력 한도는 콘솔에서도 만들 수 없고, SDK로 저장한 것의 횟수만 바꿀 수 있습니다. Redis를 쓰는
서비스에서 하루짜리 고정 윈도우는 UTC 자정(한국 시간 오전 9시)에 새로 시작합니다. 게시된 정책을 적용하는 서비스는
저장된 규칙을 읽지 않습니다. 저장한 변경을 정책에 넣고 그 정책을 게시해야 이런 서비스에 적용됩니다. 켜져 있는
규칙이면, Redis를 쓰는 서비스가 셀 수 없는 한도를 두 도구가 거절하고 쓸 수 있는 알고리즘을 알려 줍니다.

주소는 늘 저장된 규칙을 기준으로 만듭니다. 첫 변경을 저장하기 전에 하나를 더 부탁했다면, 새 주소에 둘 다 들어 있는지
확인합니다.

두 도구는 `STUDIO_CONSOLE_URL`을 지정했을 때만 있습니다. [운영 중인 환경에 추가](#운영-중인-환경에-추가)의 8단계를
봅니다. 쓰는 사람은 다음을 알고 있어야 합니다.

- **Studio에 먼저 로그인한 뒤에 주소를 엽니다.** 모델이 속아서 Studio처럼 꾸민 다른 사이트의 주소를 줄 수도 있습니다.
  올바른 주소는 앞부분이 콘솔의 주소와 같습니다. 다르면 로그인하지 말고 화면을 닫습니다.
- **이런 주소는 누구나 만들 수 있습니다.** 열기만 해서는 아무것도 바뀌지 않지만, 읽지 않고 저장하면 잘못된 값이 저장될
  수 있습니다. 다른 곳을 누르려던 클릭이 저장으로 이어지지 않도록, 내용이 끝까지 화면에 나온 뒤 1초가 지나야 저장 버튼을
  누를 수 있습니다.
- **브라우저를 조작하는 앱은 저장 버튼도 누를 수 있습니다.** 콘솔의 다른 화면도 마찬가지입니다.
- **AI 앱에 관리자의 토큰을 주지 않습니다.** 토큰이 있으면 앱이 아무에게도 묻지 않고 Admin API에 규칙을 저장할 수
  있습니다.

주소를 만든 뒤에 누군가 규칙을 바꿨다면 콘솔이 그 사실을 알리고 저장하지 않습니다. 그때는 앱에 새 주소를 부탁합니다.
콘솔은 저장하기 직전에 규칙을 한 번 더 읽습니다. 같은 묶음의 다른 한도처럼 방금 읽은 내용이 그사이 달라졌다면, 저장하지
않고 새 상태를 보여 준 뒤 다시 묻습니다.

## 내 컴퓨터에서 실행

준비할 것은 [Studio의 Compose 스택](../README.ko.md#옵션-a--docker-compose)과 같고, 8091 포트도 비어 있어야 합니다. hosts
파일(`/etc/hosts`, Windows에서는 `C:\Windows\System32\drivers\etc\hosts`)의 줄에는 이름을 두 개 더해
`127.0.0.1 keycloak keycloak.localhost studio.localhost`로 적습니다. 저장소 루트에서 실행합니다.

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml up --build
```

Studio가 평소처럼 시작되고 `http://localhost:8091/mcp`에 MCP 서버가 추가됩니다. Studio는 Keycloak 설정이 끝난 뒤에
시작되므로 기본 스택보다 1분쯤 더 걸립니다. 이 터미널에는 로그가 계속 나옵니다. `http://studio.localhost:3000`이 열리면
준비된 것이고, 다음 명령부터는 다른 터미널에서 실행합니다.

새로 만든 스택에는 규칙도 트래픽도 없으므로 물어볼 것부터 만듭니다. `http://studio.localhost:3000`에 `admin/admin`으로
로그인해 규칙을 만듭니다. 예를 들어 규칙 묶음 `login-api`에 `login-per-ip`를 만듭니다. 그다음
[데모 데이터](../README.ko.md#모니터링-키-조회-변경-기록)를 넣습니다. 데모 데이터는 `login-api`를 비롯한 규칙 묶음 세 개의
판정입니다. 게시된 정책은 없으므로, 물어보면 게시된 적이 없다는 답이 나옵니다. 이어서 [AI 앱을 연결](#ai-앱-연결)합니다.
방금 Studio에 로그인한 브라우저에서는 앱도 `admin` 계정으로 연결됩니다. 만든 규칙을
[바꿔 달라고](#규칙-바꾸기) 부탁해 볼 수도 있습니다.

두 번째 파일은 기본 스택에서 여섯 가지를 바꿉니다.

- Keycloak은 더 새로운 버전으로 실행되고 별도의 데이터 볼륨을 씁니다. 그래서 기본 스택에서 바꾼 realm 설정은 여기에 보이지
  않으며 그대로 보존됩니다.
- Keycloak 주소는 `http://keycloak.localhost:8080`입니다. Claude Code는 주소가 `localhost`, `.localhost`로 끝나는 이름,
  `127.0.0.1`, `::1`일 때만 `http`로 로그인합니다.
- Studio는 `http://studio.localhost:3000`에서 엽니다. 브라우저는 `localhost`의 쿠키를 포트와 관계없이 `localhost`에서 기다리는
  모든 프로그램에 보내는데, AI 앱도 로그인이 끝나기를 거기서 기다립니다. 이름이 다르면 Studio의 로그인 쿠키가 앱에
  전달되지 않습니다. 예전 주소 `http://localhost:3000`을 열면 새 주소로 이동합니다. 이 버전으로 바꾸기 전에 예전 주소에서
  로그인했다면, 앱을 연결하기 전에 같은 브라우저에서 예전 주소를 한 번 엽니다. 그래야 예전 로그인 쿠키가 지워집니다.
- Admin API는 토큰의 audience를 검사해 자신을 위해 발급된 토큰만 받습니다.
- 콘솔이 이 서버의 주소를 알게 되어, **AI 앱 연결 (MCP)** 화면에 앱을 연결하는 명령이 나옵니다.
- 콘솔과 이 서버가 콘솔의 주소를 알게 되어, 앱이 규칙 변경을 준비할 수 있습니다.

스택을 멈추거나 다시 시작할 때도 두 파일을 모두 지정합니다. 기본 파일만 지정하면 `down`은 MCP 서버를 멈추지 않고, `up`은
실행 중인 Keycloak을 기본 스택의 것으로 바꿉니다. 그러면 앱에서 로그인할 때 `Client not found`가 나옵니다. 스택은 이렇게
멈춥니다.

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml down
```

그다음 기본 파일만으로 `docker compose up`을 실행하면 원래 스택으로 돌아갑니다.

## AI 앱 연결

Studio UI에 `STUDIO_MCP_PUBLIC_URL`을 지정하면, 0.7.0보다 새로운 콘솔의 **AI 앱 연결 (MCP)** 화면에도 이 순서가
나옵니다. 그 화면의 명령에는 실제 주소가 들어 있습니다.

앱에 맞는 명령을 실행하면 브라우저에 Keycloak이 열립니다. Studio 계정으로 로그인합니다. 그 브라우저에서 이미 Studio에
로그인했다면 로그인 화면 없이 그 계정으로 이어집니다. 앱이 규칙, 게시된 정책, 트래픽 통계를 읽도록 허용할지 Keycloak이
물으면 `Yes`를 누릅니다. Keycloak이 이 답을 기억하므로 다음 앱부터는 묻지 않습니다.

아래 명령에는 내 컴퓨터에서 실행한 스택의 주소가 들어 있습니다. 직접 설치한 서버라면 `STUDIO_MCP_PUBLIC_URL`에 지정한 주소로
바꿉니다.

Claude Code 2.1.186 이상. 더 오래된 버전에서는 두 번째 명령 대신 Claude Code 안에서 `/mcp`를 엽니다.

```bash
claude mcp add --transport http --scope user --client-id fluxgate-mcp-client fluxgate http://localhost:8091/mcp
```

```bash
claude mcp login fluxgate
```

Claude Code가 열려 있다면 다시 시작합니다. 그래야 새 서버를 찾습니다.

Codex CLI는 서버를 추가하면서 바로 로그인합니다.

```bash
codex mcp add fluxgate --url http://localhost:8091/mcp --oauth-client-id fluxgate-mcp-client
```

다른 앱에는 서버 주소, 클라이언트 ID `fluxgate-mcp-client`, 스코프 `studio.read`를 입력합니다. 주소는
`STUDIO_MCP_PUBLIC_URL`과 똑같이 넣고, 끝에 슬래시를 붙이지 않습니다. 이 클라이언트에는 비밀값이 없습니다.

Keycloak은 로그인 뒤에 `localhost`와 `127.0.0.1`로만 돌아가므로 앱과 브라우저가 같은 컴퓨터에 있어야 합니다. SSH로 접속한
컴퓨터에서도 먼저 위의 명령으로 서버를 추가합니다. `codex mcp add`는 주소를 출력한 뒤 그 컴퓨터의 브라우저를 기다리므로
Ctrl+C로 멈춥니다. 서버는 추가된 채로 남습니다. 그다음 `claude mcp login fluxgate --no-browser`나
`codex mcp login fluxgate --no-browser`(Codex 0.156 이상)를 실행하고, 화면에 나온 주소를 내 브라우저에서 열어 로그인합니다.
그러면 브라우저가 열리지 않는 주소로 이동하는데, 주소창에 남은 이 주소를 터미널에 붙여 넣습니다.

로그인은 Keycloak 세션이 유지되는 동안 이어집니다. Keycloak 기본값으로는 30분 동안 쓰지 않거나 10시간이 지나면 끝납니다.
관리자가 realm의 `SSO Session Idle`과 `SSO Session Max`로 바꿀 수 있습니다.

세션이 끝난 뒤 새 대화를 시작하면, 앱이 이 서버의 도구 없이 답하면서 다시 로그인해야 한다고 알려 주지 않을 수 있습니다. 답이
FluxGate와 상관없어 보이면 `claude mcp list`를 실행합니다. `Needs authentication`이 나오면 `claude mcp login fluxgate`로 다시
로그인합니다. Codex에서는 `codex mcp login fluxgate`로 다시 로그인합니다.

Studio에서 로그아웃해도 이 세션은 끝나지 않고 앱은 계속 연결되어 있습니다. 앱의 접근을 끊으려면 로그인할 때 쓴 브라우저에서
`<realm 주소>/protocol/openid-connect/logout`을 열고 `Logout`을 누릅니다. 내 컴퓨터에서 실행한 스택이라면
`http://keycloak.localhost:8080/realms/fluxgate/protocol/openid-connect/logout`입니다. 앱의 접근은 30초 안에 끊기고, 다시
쓰려면 새로 로그인해야 합니다.

앱에서 서버를 빼려면 `claude mcp logout fluxgate`와 `claude mcp remove fluxgate`를 차례로 실행합니다. Codex에서도
`codex mcp logout fluxgate`와 `codex mcp remove fluxgate`로 똑같이 합니다.

## 접근 제한

- 앱이 받는 토큰은 이 서버에서만 유효합니다. Admin API는 이 토큰을 거절합니다.
- 서버는 이 토큰을 Keycloak에 보내 Admin API용 토큰으로 교환합니다. 교환한 토큰에는 `user` 역할만 들어갑니다. 그래서
  관리자도 이 서버에서는 조회자 권한으로 읽습니다. `user` 없이 `admin` 역할만 있는 계정은 아무것도 볼 수 없습니다.
- Studio에서 조회자에게 보이도록 정한 메뉴가 여기에도 적용됩니다. 꺼 둔 메뉴의 도구는 `access_denied`로 답합니다.
- 변경을 준비하는 도구는 규칙을 읽고 주소를 만들 뿐입니다. 위의 권한으로는 저장할 수 없습니다. 저장하려면 관리자가
  콘솔에 로그인해 있어야 합니다.
- 한 사람이 1분에 30번까지 호출할 수 있습니다.

## 운영 중인 환경에 추가

Keycloak 26.2 이상, Studio 0.6.1 이상, HTTPS를 제공하는 리버스 프록시가 필요합니다.

1. **Keycloak 준비.** [docker/keycloak-mcp-setup](../docker/keycloak-mcp-setup/README.ko.md)의 설정 스크립트를 실행합니다.
   클라이언트 세 개와 클라이언트 스코프 하나를 추가하고, Studio UI가 받는 토큰의 audience에 Admin API를 넣습니다. 여러 번
   실행해도 됩니다.
2. **Admin API 확인.** `STUDIO_JWT_VALIDATE_AUDIENCE`가 `true`여야 합니다. `dev` 프로필이 아니면 기본값이 `true`입니다. 꺼져
   있으면 Admin API가 `/actuator/metrics`에서 AI 앱의 토큰을 받아들입니다.
3. **서버 실행.** 저장소 루트에서 이미지를 만들고, 최소한 아래 설정으로 실행합니다.

   ```bash
   docker build -t fluxgate-studio-mcp fluxgate-studio-mcp
   ```

   ```bash
   docker run -d --name fluxgate-studio-mcp --memory 768m --restart unless-stopped -p 127.0.0.1:8091:8091 \
     --network studio-network \
     -e STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp \
     -e KEYCLOAK_ISSUER_URI=https://keycloak.example.com/realms/fluxgate \
     -e STUDIO_ADMIN_API_URL=http://admin-api:8090 \
     -e STUDIO_MCP_CLIENT_SECRET \
     fluxgate-studio-mcp
   ```

   값 없이 쓴 `-e STUDIO_MCP_CLIENT_SECRET`은 셸의 변수를 그대로 넘깁니다. 1단계에서 만든 비밀값입니다.

   `--network`에는 Admin API가 있는 Docker 네트워크를 적습니다. `admin-api`라는 이름은 그 네트워크 안에서만 쓸 수
   있습니다. 네트워크 이름은 `docker network ls`로 확인합니다. Admin API에 어디서나 접속할 수 있는 주소가 있으면
   `--network`를 빼고 그 주소를 `STUDIO_ADMIN_API_URL`에 적습니다.

   컨테이너 메모리는 768MB 이상으로 잡습니다. 절반을 Java 힙으로 씁니다. 힙이 모자라면 서버가 스스로 종료되므로 재시작
   정책을 꼭 지정합니다.
4. **리버스 프록시 연결.** 프록시가 HTTPS를 제공하고, 클라이언트마다 열 수 있는 연결 수를 제한합니다. `/mcp`, 그리고
   `/.well-known/oauth-protected-resource`로 시작하는 주소만 전달합니다. 토큰이 길 수 있으므로 요청 헤더는 16KB까지
   허용합니다. 운영 문서에 [nginx 설정 예](../docs/operations/studio-mcp.ko.md#nginx-설정-예)가 있습니다.
5. **밖에서 확인.** 첫 번째 응답은 401이고 `WWW-Authenticate`에 공개 주소가 보여야 합니다.

   ```bash
   curl -i -X POST https://mcp.example.com/mcp
   ```

   이어서 이 헤더의 `resource_metadata`에 적힌 주소를 엽니다. 앱은 이 문서에서 로그인할 곳을 알아냅니다. 공개 주소와
   realm 주소가 적힌 JSON이 나와야 합니다. `keycloak.localhost`가 나오면 `KEYCLOAK_ISSUER_URI`를 지정하지 않은 것입니다.

   ```bash
   curl https://mcp.example.com/.well-known/oauth-protected-resource/mcp
   ```

6. **질문해 보기.** 여기까지는 이 서버만 동작해도 나오는 응답입니다. 공개 주소로 [앱을 연결](#ai-앱-연결)하고 "지난 1시간
   동안 요청을 가장 많이 막은 규칙 묶음은?"이라고 물어봅니다. 이때는 Keycloak과 Admin API도 동작해야 합니다. 실패하면
   [MCP 서버 운영](../docs/operations/studio-mcp.ko.md)을 봅니다.
7. **콘솔에 주소 지정.** 0.7.0보다 새로운 Studio UI가 필요합니다. Studio UI에도 `STUDIO_MCP_PUBLIC_URL`로 같은 주소를
   지정하고 UI를 다시 시작합니다. 컨테이너라면 `docker compose up -d`처럼 새로 만들어야 새 값을 받습니다. 그러면 모든
   사용자가 콘솔의 **AI 앱 연결 (MCP)** 화면에서 연결 명령을 볼 수 있습니다.
8. **규칙 변경 허용(선택).** 0.7.0보다 새로운 Admin API, Studio UI, MCP 서버가 필요합니다. 이 순서대로 업데이트합니다.
   그다음 콘솔을 여는 주소를 경로 없이 `STUDIO_CONSOLE_URL`에 지정합니다. 예를 들면 `https://studio.example.com`입니다.
   Studio UI를 먼저, 이 서버를 나중에 다시 시작합니다. 순서가 바뀌면 콘솔이 아직 열지 못하는 주소를 앱이 주게 됩니다.
   열려 있는 앱은 다시 시작해야 [새 도구 두 개](#규칙-바꾸기)를 찾습니다. 끌 때는 반대 순서로 변수를 뺍니다.

`KEYCLOAK_ISSUER_URI`에는 `https`로 시작하는 주소를 지정합니다. AI 앱이 이 주소에서 로그인하는데 Claude Code는 `http`를
거절합니다. Admin API의 `KEYCLOAK_ISSUER_URI`와 Studio UI의 `KEYCLOAK_ISSUER`에도 같은 주소를 지정합니다.

서버는 Admin API로도 토큰을 보내고, `STUDIO_MCP_TOKEN_ENDPOINT`를 지정했다면 그 주소로도 보냅니다. 그래서 이 주소들도
`https`로 지정합니다. 이 연결이 한 컴퓨터 안이나 외부와 분리된 컨테이너 네트워크 안에만 머물 때는 `http`를 써도 됩니다.
인증서를 사내 인증 기관이 발급했다면 [신뢰 저장소](../docs/operations/studio-mcp.ko.md#사내-인증-기관의-인증서)를 지정해야
합니다.

컨테이너는 root가 아닌 계정으로 실행됩니다. 쓰기 가능한 디스크는 `/tmp`만 있으면 되고, 아무것도 저장하지 않습니다.

## 설정

| 변수 | 기본값 | 의미 |
|------|--------|------|
| `STUDIO_MCP_CLIENT_SECRET` | 없음, 필수 | Keycloak 클라이언트 `fluxgate-studio-mcp`의 비밀값. 줄바꿈이 들어 있으면 서버가 시작되지 않습니다. 파일에서 읽은 값은 끝에 줄바꿈이 붙어 있을 때가 많습니다 |
| `STUDIO_MCP_PUBLIC_URL` | `http://localhost:8091/mcp` | AI 앱이 쓰는 주소. Keycloak 설정 스크립트에 지정한 주소와 글자 하나까지 같아야 합니다. Keycloak이 그 주소를 토큰에 넣기 때문입니다 |
| `KEYCLOAK_ISSUER_URI` | `http://keycloak.localhost:8080/realms/fluxgate` | 토큰에 적히는 realm 주소. Keycloak이 `<realm 주소>/.well-known/openid-configuration`에서 `issuer`로 보여 주는 값입니다 |
| `STUDIO_ADMIN_API_URL` | `http://localhost:8090` | Admin API 주소 |
| `STUDIO_CONSOLE_URL` | 비어 있음 | 콘솔을 여는 주소. `https://studio.example.com`처럼 경로 없이 적습니다. 지정하면 앱이 [규칙 변경을 준비](#규칙-바꾸기)할 수 있습니다. Studio UI에도 같은 값을 지정합니다 |
| `STUDIO_CHECK_REDIS_LIMITS` | `true` | Redis를 쓰는 서비스가 셀 수 있는 한도만 준비할지 정합니다. Admin API와 같은 값을 지정합니다 |
| `KEYCLOAK_JWK_SET_URI` | realm 주소에서 계산 | 서명 키를 받는 주소. 서버와 브라우저가 서로 다른 주소로 Keycloak에 접속할 때 지정합니다 |
| `STUDIO_MCP_TOKEN_ENDPOINT` | realm 주소에서 계산 | 토큰을 교환하는 주소. 위와 같은 경우에 지정합니다. 이때 Keycloak에 고정된 공개 주소(`KC_HOSTNAME`)가 있어야 합니다. 없으면 Keycloak이 모든 교환을 거절하고, 앱은 로그인할 때마다 401을 받습니다 |
| `STUDIO_MCP_CALLS_PER_MINUTE` | `30` | 한 사람의 1분당 도구 호출 수 |
| `STUDIO_MCP_TOKEN_CACHE_SECONDS` | `30` | 교환한 토큰을 다시 쓰는 시간. 0부터 300까지 지정합니다. 로그아웃은 늦어도 이 시간 뒤에 적용됩니다 |
| `STUDIO_MCP_ALLOWED_HOSTS` | 비어 있음 | 지정하면 `Host` 헤더가 다른 요청을 거절합니다. 포트와 대소문자까지 헤더 전체를 비교합니다. 헬스 체크가 보내는 값도 `127.0.0.1:8091`처럼 그대로 넣습니다 |
| `STUDIO_MCP_ALLOWED_ORIGINS` | 비어 있음 | 브라우저에서 이 서버를 부를 수 있는 웹 페이지. `https://studio.example.com`처럼 소문자로 쓰고 경로와 기본 포트는 뺍니다. 비워 두면 모두 거절합니다 |
| `STUDIO_MCP_LEGACY_CLIENTS` | `true` | 2025년 규격 앱도 지원합니다. Codex에 필요합니다 |
| `STUDIO_MCP_MAX_RESULT_BYTES` | `32768` | 이보다 긴 목록은 잘라서 돌려주고 잘렸다고 표시합니다. 규칙 하나처럼 자를 수 없는 결과는 `backend_error`로 답합니다 |
| `SERVER_PORT` | `8091` | 서버 포트 |
| `SERVER_ADDRESS` | `127.0.0.1`, 이미지에서는 `0.0.0.0` | 서버가 요청을 받을 네트워크 주소. `0.0.0.0`은 이 컴퓨터의 모든 주소를 뜻합니다 |

값이 여러 개면 쉼표로 나눕니다. 잘못된 값이 있으면 서버가 시작되지 않고, 어떤 변수인지 메시지로 알려 줍니다. 시간 제한과
크기 설정은 [운영 문서](../docs/operations/studio-mcp.ko.md#나머지-설정)에 있습니다.

`STUDIO_MCP_LEGACY_CLIENTS=false`이면 2025년 규격 앱은 어떤 규격이 필요한지 알려 주지 않는 400 응답만 받습니다. 2025-03-26 규격의
로그인 방식만 아는 앱은 이 값과 상관없이 로그인할 수 없습니다. 메시지 여러 개를 한 요청에 묶는 방식도 2025-03-26 규격에만 있으며,
이 서버는 받지 않습니다.

## 운영

- `GET /actuator/health`는 서버가 실행 중이면 `UP`으로 답합니다. Keycloak이나 Admin API의 상태는 보지 않습니다.
- 도구를 호출할 때마다 계정 ID, 앱, 결과, 인자를 로그 한 줄로 남깁니다. 로그 수준을 그대로 두면 토큰과 결과 내용은 남지
  않습니다. 루트 로거나 `org.apache.coyote`를 `TRACE`로 바꾸면 안 됩니다. 사용자의 토큰이 로그에 찍힙니다.
- 서버는 세션을 두지 않으므로 여러 대를 함께 실행할 수 있습니다. 분당 호출 수는 서버마다 따로 셉니다.

[MCP 서버 운영](../docs/operations/studio-mcp.ko.md)에서 오류 응답과 로그의 뜻, 로그아웃이나 새 키가 적용되는 시점, 큰 응답에
필요한 메모리를 설명합니다.

## 개발

Java 21이 필요하고 Maven은 `./mvnw`로 실행합니다. 테스트에는 Docker나 Keycloak이 필요 없습니다.

```bash
cd fluxgate-studio-mcp
./mvnw verify spotless:check
```

라인 커버리지 80%, 브랜치 커버리지 70%에 못 미치면 빌드가 실패합니다.

테스트는 Admin API 0.6.1에서 기록해 둔 응답(`src/test/resources/fixtures`)을 씁니다. 그래서 Admin API의 엔드포인트가 바뀌어도
테스트는 통과합니다. 이 서버가 호출하는 엔드포인트 9개는 `AdminEndpoint.java`에 있습니다. 그중 하나를 바꿨다면 Compose 스택을
실행하고 그 엔드포인트를 쓰는 도구를 직접 써 봅니다.
