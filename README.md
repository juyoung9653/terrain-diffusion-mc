# Terrain Diffusion MC

[모드 소개](https://modrinth.com/mod/terrain-diffusion) · [버전별 다운로드](https://github.com/xandergos/terrain-diffusion-mc/releases) · [문제 신고](https://github.com/xandergos/terrain-diffusion-mc/issues/new)

[Terrain Diffusion](https://github.com/xandergos/terrain-diffusion)으로 지형 높이와 기후를 계산하고, 그 결과에 맞춰 마인크래프트의 산맥과 해안, 바이옴을 만듭니다.
기반 연구는 SIGGRAPH 2026에 채택됐습니다.

## 설치할 버전 고르기

이 작업본은 마인크래프트 1.21.1을 기준으로 합니다. 내려받는 모드의 게임 버전과 모드 로더를 먼저 확인하세요.
[NeoForge](https://neoforged.net/) 또는 [Fabric](https://fabricmc.net/)과 [Fabric API](https://modrinth.com/mod/fabric-api)를 사용합니다.

| 환경 | 모드 파일 | 추가 준비 |
| --- | --- | --- |
| Windows에서 그래픽카드 사용 | `-windows` 권장 | 없음 |
| NVIDIA 그래픽카드로 CUDA 사용 | `-cuda` | [CUDA와 cuDNN 설치](CUDA_INSTALL.md) |
| macOS 등 그 밖의 환경 | CPU 버전 | Apple Silicon은 CoreML 가속을 자동으로 사용 |

그래픽 메모리는 약 1.5GB, 모델을 위한 메모리는 약 2.5GB가 필요합니다.
게임과 다른 모드에 필요한 메모리도 따로 확보하세요. 가속 없이 CPU로 지형을 만들면 오래 걸릴 수 있습니다.

## 처음 시작하기

1. 사용하는 버전의 JAR 파일 하나를 마인크래프트의 `mods/` 폴더에 넣습니다.
2. 인터넷에 연결한 상태에서 처음 실행하면 모델 약 2.5GB를 내려받습니다.
3. 새 월드에서 **Terrain Diffusion**을 선택하고 **Customize → World Scale**에서 배율을 정합니다.
4. 월드를 만들면 원점 근처에서 육지를 찾습니다. 주변이 바다라면 시간이 더 걸릴 수 있습니다.

### 월드 설정

배율은 1~6 중에서 고릅니다. 처음에는 **2**를 권장합니다.

| 배율 | 한 블록이 나타내는 거리 | 특징 |
| --- | --- | --- |
| 1 | 30m | 넓은 지역을 빠르게 이동할 수 있고 지형 계산이 자주 일어납니다. |
| 2 | 15m | 이동 거리와 지형 크기가 균형을 이룹니다. |
| 3~6 | 10~5m | 같은 지형이 더 넓고 높아져 CPU 부담이 커질 수 있습니다. |

월드 최대 높이도 배율에 따라 정해집니다. 새 월드에서는 실제 높이 10,000m를 기준으로 계산합니다.

- **강**은 별도 강 모드와 강 미리보기가 꺼져 있으면 [내장 강 Orogeny 6판](tools/orogeny/README.md)을 사용합니다.
- **바이옴**은 [Terralith 호환 팩](docs/worldgen.md#terralith-compatibility-1211)을 선택해 확장할 수 있습니다.
- **마을**은 [구조물 설정](docs/structures.md)에서 간격과 분포를 조절합니다. 사막 마을끼리는 외곽 기준으로 최소 1,000칸을 둡니다.
- **지하**는 기본 월드에서 Y=-64까지 이어집니다. [더 깊은 지하와 지하수](docs/geology.md)는 새 월드에서 선택합니다.

### 기존 월드를 열기 전에

기존 청크의 지형과 구조물은 그대로 남습니다. 물이 흐르거나 자갈이 떨어지는 평소의 블록 변화는 계속됩니다.
새로 탐험하는 청크에는 바뀐 생성 규칙이 적용되어 경계에서 경사나 식생이 달라질 수 있습니다.

예전 강 생성 방식을 쓴 월드는 당시의 모드와 설정을 유지하세요. 강 데이터를 지우면 물길이 끊길 수 있습니다.
[이전 월드 호환 안내](docs/worldgen.md#기존-월드의-강)에서 저장된 방식과 맞는 구성을 확인하세요.

## 지도와 위치 찾기

게임에서 `/td-explore`를 입력하고 채팅의 링크를 누르면 브라우저에서 지도를 볼 수 있습니다.
기본 주소는 `http://localhost:19801`입니다. 왼쪽 지도를 눌러 확대하고 상세 지도에서 좌표를 확인하세요.
기후별 검색도 가능합니다.

상세 지도에서 **바이옴**을 켜면 현재 월드의 지표를 최대 128블록 폭으로 확대합니다.
색은 예상 바이옴이고 선은 4블록 간격으로 확인한 경계입니다. 마우스를 올리면 좌표와 바이옴 ID가 나옵니다.
이미 생성된 청크는 저장된 높이와 바이옴도 보여 줍니다. 이 기능은 기본으로 꺼져 있으며 현재 월드의 시드에서만 작동합니다.

미리보기는 부호 있는 시드와 부호 없는 64비트 십진수를 받습니다.
미리보기 시드를 바꿔도 플레이 중인 월드의 시드와 저장된 지형 계산 결과는 유지됩니다.

권한 레벨 2 이상이면 아직 생성되지 않은 지역도 검색할 수 있습니다.

```text
/td-locate biome terrain-diffusion-mc:ecology/temperate_forest 8192
/td-locate structure #minecraft:village 65536 600
/td-locate status
/td-locate cancel
```

검색은 일부 후보만 확인합니다. 결과가 없어도 범위 안에 대상이 있을 수 있습니다.
[검색 범위와 제한 시간](docs/structures.md#위치-검색)을 참고하세요.

## 게임 설정 파일

첫 실행 후 `config/terrain-diffusion-mc.properties`에서 바꿀 수 있습니다.

| 설정 | 동작 |
| --- | --- |
| `inference.device` | `cpu`, `gpu`, `auto` 중 선택합니다. GPU 버전은 기본값이 `gpu`라서 그래픽카드를 찾지 못하면 시작을 멈춥니다. CPU 버전의 기본값은 `auto`입니다. |
| `inference.offload_models` | 기본값 `true`는 사용하지 않는 모델을 내려 그래픽 메모리를 약 1.5~2GB 사용합니다. 여유가 2.5GB 이상이면 `false`를 시험할 수 있습니다. |
| `validate_model` | 기본값 `true`는 기존 모델 파일의 SHA-256을 확인합니다. 직접 준비한 모델을 쓸 때만 변경하세요. |
| `explorer.port` | 지도 포트입니다. 기본값은 `19801`입니다. |
| `spawn_search.initial_size`, `spawn_search.max_size` | 처음 육지를 찾는 범위입니다. 기본값은 모델의 저해상도 지도에서 16부터 128까지이며 8씩 늘립니다. |

## 자주 생기는 문제

| 증상 | 확인할 항목 |
| --- | --- |
| `A dynamic link library (DLL) initialization routine failed` | [Java 21](https://learn.microsoft.com/en-us/java/openjdk/download) 업데이트와 게임이 실제로 사용하는 Java 경로를 확인하세요. |
| `LoadLibrary failed with error 126` | CUDA 버전이라면 [CUDA와 cuDNN 문제 해결](CUDA_INSTALL.md#troubleshooting)을 확인하세요. |
| `Failed to load terrain-diffusion models` | 로그에 메모리 부족이 표시되는지 확인하고 마인크래프트에 할당한 메모리를 늘려 보세요. |

그 밖의 오류는 [실행 환경별 문제 해결](docs/build.md#native-runtime-startup-failures)을 참고하세요.

## 더 알아보기

| 찾는 내용 | 문서 |
| --- | --- |
| 기후, 지형 입력 지도, 생태계, 호환 팩 | [월드 생성](docs/worldgen.md) · [내장 강](tools/orogeny/README.md) · [지하 지형](docs/geology.md) |
| 배치 간격, 마을, 지면과의 연결 | [구조물](docs/structures.md) |
| 검사 월드, 성능 측정, 결과 보관 | [검사 절차](docs/validation.md) · [청크 측정](tools/chunk_profile/README.md) |
| 소스 빌드, 사진 검토, 설치와 복구 | [빌드와 설치](docs/build.md) |
| 과거 문제와 측정값 | [실험 기록](docs/history.md) · [기여자](CONTRIBUTORS.md) |
