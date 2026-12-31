# Studio MCP 서버를 위한 Keycloak 설정 스크립트

[English](README.md)

AI 앱에서 Studio 계정으로 로그인할 수 있도록, [Studio MCP 서버](../../fluxgate-studio-mcp/README.ko.md)에 필요한 항목을
Studio의 realm에 추가하는 스크립트입니다. `docker-compose.mcp.yml`은 시작할 때마다 이 스크립트를 실행합니다. 직접 운영하는
Keycloak에는 한 번 실행하면 됩니다.

Keycloak 26.2 이상이 필요합니다. 26.4.7과 26.8.4에서 테스트했습니다.

## 추가하는 항목

| 항목 | 용도 |
|------|------|
| 클라이언트 `fluxgate-mcp-client` | AI 앱이 로그인할 때 씁니다. 비밀값이 없고, 사람마다 한 번 동의를 받으며, 로그인 뒤 돌아갈 주소로 `localhost`와 `127.0.0.1`만 허용합니다 |
| 클라이언트 `fluxgate-studio-mcp` | MCP 서버가 토큰을 교환할 때 씁니다. 비밀값이 있고 `user` 역할만 넘깁니다 |
| 클라이언트 `fluxgate-studio-admin-api` | 토큰의 audience에 들어가 Admin API를 가리킵니다. 이 클라이언트로는 로그인할 수 없습니다 |
| 클라이언트 스코프 `studio.read` | 사용자가 AI 앱에 허용하는 권한 |

이미 있는 항목은 많아야 세 가지를 바꿉니다.

- Studio UI가 쓰는 클라이언트 `fluxgate-studio`에 `studio-admin-api-audience` 매퍼를 추가합니다. 이 매퍼가 있어야 Admin API가
  토큰의 audience를 검사할 수 있습니다.
- 클라이언트 스코프 `offline_access`를 realm의 공개 메타데이터에서 숨깁니다. 이 스코프가 보이면 AI 앱이 함께 요청할 수
  있는데, 클라이언트 `fluxgate-mcp-client`에는 이 스코프가 없어서 Keycloak이 `invalid_scope` 오류로 로그인을 거절합니다.
  `STUDIO_MCP_HIDE_OFFLINE_ACCESS=false`로 지정하면 숨기지 않지만, 그런 앱은 로그인할 수 없습니다.
- `STUDIO_CONSOLE_URL`을 지정하면 클라이언트 `fluxgate-studio`가 로그인 뒤 그 주소로도 돌아갈 수 있게 합니다. 이미 허용된
  주소는 그대로 둡니다. Compose 스택에서는 Studio의 주소가 기본 스택과 달라서 필요합니다. 지정하지 않으면 주소를 건드리지
  않습니다.

MCP 서버용 토큰은 항상 RS256으로 서명됩니다. MCP 서버가 다른 알고리즘을 받지 않기 때문입니다. realm에 쓸 수 있는 RS256용 RSA
키가 없으면 AI 앱에서 처음 로그인할 때 Keycloak이 `fallback-RS256`이라는 키를 추가합니다. 다른 클라이언트의 서명 알고리즘은
그대로입니다.

위에 적힌 이름의 클라이언트나 클라이언트 스코프 `studio.read`가 realm에 이미 있으면 스크립트가 그 설정을 `json/`에 적힌
값으로 덮어씁니다. Admin API의 audience로 쓰려고 `fluxgate-studio-admin-api`를 만들어 둔 곳이 여기에 해당할 수 있습니다. 이런
클라이언트에 서비스 계정이 있으면 그 클라이언트로 로그인하는 프로그램이 있을 수 있으므로, 아무것도 바꾸지 않고 멈춥니다. 그
프로그램에 쓸 클라이언트를 따로 만들고, 기존 클라이언트에서 `Service account roles`를 끈 뒤 다시 실행합니다.

사용자, 역할, 다른 클라이언트는 건드리지 않습니다.

## 직접 운영하는 Keycloak에 적용

MCP 서버의 비밀값을 만들어 안전한 곳에 보관합니다. 나중에 MCP 서버에도 같은 값을 넣어야 합니다.

```bash
export STUDIO_MCP_CLIENT_SECRET="$(openssl rand -hex 32)"
```

Keycloak 관리자 비밀번호를 화면에 보이지 않게 입력합니다.

```bash
read -rs KC_BOOTSTRAP_ADMIN_PASSWORD && export KC_BOOTSTRAP_ADMIN_PASSWORD
```

서버 전체 관리자가 아닌 계정에는 이 realm에 대한 `manage-realm`, `manage-clients`, `view-users` 역할이 필요합니다. 계정이 이
realm에 속해 있으면 아래 명령에 `-e KEYCLOAK_ADMIN_REALM=fluxgate`를 더합니다.

저장소 루트에서 설정 스크립트를 실행합니다. 두 주소와 realm, 계정은 환경에 맞게 바꿉니다.

```bash
docker run --rm \
  -v "$PWD/docker/keycloak-mcp-setup:/opt/fluxgate/keycloak-mcp-setup:ro" \
  -e KEYCLOAK_URL=https://keycloak.example.com \
  -e KEYCLOAK_REALM=fluxgate \
  -e STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp \
  -e STUDIO_MCP_CLIENT_SECRET \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=admin \
  -e KC_BOOTSTRAP_ADMIN_PASSWORD \
  --entrypoint /bin/bash \
  quay.io/keycloak/keycloak:26.8.4 \
  /opt/fluxgate/keycloak-mcp-setup/setup.sh
```

Keycloak의 인증서를 사내 인증 기관이 발급했다면 이 명령에
[신뢰 저장소를 지정하는 두 줄](../../docs/operations/studio-mcp.ko.md#사내-인증-기관의-인증서)을 더합니다.

항목마다 새로 만들었는지, 고쳤는지, 그대로인지 출력됩니다. 종료 코드 0이면 모두 준비된 것입니다. 1이나 2로 끝나면 마지막
몇 줄에 원인이 나옵니다.

비밀값이나 공개 주소를 바꿨을 때처럼 필요하면 언제든 다시 실행해도 됩니다. 이때 `json/`에 적힌 설정은 파일의 값으로
돌아가므로, 그 설정을 손으로 바꾼 내용은 없어집니다. 스크립트가 만든 클라이언트와 `studio.read`에 손으로 추가한 매퍼와 역할
매핑도 없어집니다. Studio UI의 클라이언트에 `studio.read`를 추가했다면 빠지고, `offline_access`는 다시 숨겨집니다. 로고처럼
`json/`에 없는 나머지 설정은 그대로 남습니다.

스크립트는 입력값, 관리자 로그인, Keycloak 버전, realm을 먼저 확인한 뒤에 바꾸기 시작합니다. 확인하다가 멈췄다면 바뀐 것이
없습니다. 그 뒤에 멈췄다면 일부 항목은 이미 만들어져 있습니다. 어느 쪽이든 원인을 고치고 다시 실행합니다.

스크립트가 정상으로 끝나도 realm의 클라이언트 정책(client policies) 때문에 로그인하지 못할 수 있습니다. 클라이언트 설정을
바꾸는 정책은 스크립트가 찾아내지만, 로그인하거나 토큰을 교환할 때만 작동하는 정책은 알아낼 수 없습니다. 경량 액세스
토큰(lightweight access token)을 쓰게 하거나 confidential 클라이언트만 허용하는 정책이 그런 예입니다. 이런 정책은
`fluxgate-mcp-client`와 `fluxgate-studio-mcp`에 적용되지 않게 합니다.

## 역할 검사

MCP 서버는 조회자보다 큰 권한을 받으면 안 됩니다. 그래서 스크립트는 마지막 단계에서 Admin API용 토큰에 `user` 말고 다른
역할이 들어갈 길이 있는지 검사합니다. 그런 길을 찾으면 실패로 끝나고 원인을 알려 줍니다. 흔한 원인은 두 가지입니다.

- realm 역할 `user`가 다른 역할을 포함합니다.
- 누군가 클라이언트 스코프 `basic`이나 `roles`에 매퍼를 추가했습니다. 사용자의 그룹을 모든 토큰에 넣는 매퍼가 대표적입니다.
  그런 매퍼는 필요한 클라이언트에 직접 붙입니다. 이런 매퍼는 토큰도 길게 만드는데, Admin API는 8KB가 넘는 요청 헤더를
  거절합니다.

Compose 스택에서 검사만 따로 실행하려면 다음 명령을 씁니다.

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml run --rm --no-deps \
  --entrypoint /bin/bash keycloak-mcp-setup /opt/fluxgate/keycloak-mcp-setup/check-token-b-roles.sh
```

직접 운영하는 Keycloak에서는 위의 `docker run` 명령에서 `setup.sh`를 `check-token-b-roles.sh`로 바꿔 실행합니다.

이 검사는 설정과 예시 토큰을 읽는 방식이라 모든 경우를 찾지는 못합니다. MCP 서버가 토큰을 쓸 때마다 직접 확인하고, 다른
역할이 들어 있으면 거절합니다.

## 설정값

| 변수 | 기본값 | 의미 |
|------|--------|------|
| `STUDIO_MCP_CLIENT_SECRET` | 없음, 필수 | 클라이언트 `fluxgate-studio-mcp`의 비밀값. 255자까지 됩니다 |
| `KC_BOOTSTRAP_ADMIN_USERNAME`, `KC_BOOTSTRAP_ADMIN_PASSWORD` | 없음, 필수 | 변경을 실행할 관리자 |
| `STUDIO_MCP_PUBLIC_URL` | `http://localhost:8091/mcp` | AI 앱이 쓰는 주소. MCP 서버의 값과 글자 하나까지 같아야 합니다 |
| `KEYCLOAK_URL` | `http://keycloak:8080` | Keycloak 주소 |
| `KEYCLOAK_REALM` | `fluxgate` | Studio의 realm |
| `KEYCLOAK_ADMIN_REALM` | `master` | 관리자가 속한 realm |
| `STUDIO_UI_CLIENT_ID` | `fluxgate-studio` | Studio UI의 클라이언트 |
| `STUDIO_CONSOLE_URL` | 없음 | Studio UI의 클라이언트가 추가로 허용할 Studio UI의 주소. 예를 들어 `https://studio.example.com`이고 끝에 슬래시가 없습니다 |
| `STUDIO_MCP_HIDE_OFFLINE_ACCESS` | `true` | `false`면 클라이언트 스코프 `offline_access`를 그대로 둡니다 |
| `KEYCLOAK_WAIT_SECONDS` | `120` | Keycloak을 기다리는 시간 |
| `CHECK_CLIENT_ROLES` | `true` | `false`면 `fluxgate-studio-mcp`의 설정에서 클라이언트 역할을 찾는 단계를 건너뜁니다. 클라이언트가 많은 realm에서는 이 단계가 오래 걸립니다. 예시 토큰은 그대로 검사합니다 |
| `ROLE_CHECK_USERS_PER_ROLE`, `ROLE_CHECK_MAX_USERS` | `20`, `100` | 역할 검사가 살펴볼 사용자 수. 역할별 한도와 전체 한도입니다 |

Compose 스택에서는 `STUDIO_MCP_CLIENT_SECRET`과 `STUDIO_MCP_PUBLIC_URL`만 셸에서 지정할 수 있습니다. 다른 변수는
`docker-compose.mcp.yml`에서 `keycloak-mcp-setup` 서비스의 `environment`에 추가합니다.

## 되돌리기

MCP 서버를 멈춘 뒤 Keycloak 콘솔에서 클라이언트 `fluxgate-mcp-client`와 `fluxgate-studio-mcp`, 클라이언트 스코프 `studio.read`를
지웁니다. 클라이언트 `fluxgate-studio-admin-api`와 Studio UI 클라이언트의 매퍼는 남겨 둡니다. Admin API가 토큰을 검사할 때
씁니다.

클라이언트 스코프 `offline_access`는 숨겨진 채로 남습니다. 다시 보이게 하려면 이 스코프의 설정에서
`Include in OpenID Provider Metadata`를 켭니다.
