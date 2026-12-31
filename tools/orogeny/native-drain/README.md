# Orogeny v6 강의 흐름 방향 계산 실험

Windows x64와 AVX2를 지원하는 CPU에서만 쓸 수 있는 선택 기능이다. 기본값은 기존 Java 계산이다. 미리 생성한 지형이나 AI 결과를 읽지 않는다.

## 빌드와 검증

Visual Studio 2022 Build Tools의 C++ x64 도구와 JDK 21을 사용한다. 다른 설치 위치는 환경 변수 `TD_VCVARS64`에 vcvars64.bat의 경로, `JAVA_HOME`에 JDK 폴더를 지정한다. JNA 5.14.0과 SLF4J API 2.0.9는 이 저장소의 Gradle 캐시 또는 사용자 Gradle 캐시에서 읽는다. 기존 Java 대조군은 Git 커밋 `09280af`에서 가져온다.

저장소 최상위에서 다음 명령을 실행한다.

```powershell
python -X utf8 -B tools/orogeny/native-drain/run.py --build --check
```

이미 빌드한 DLL을 다시 확인할 때는 `--check`만 사용한다. C++ 컴파일은 `cl.exe /O2 /std:c++17 /utf-8 /arch:AVX2 /fp:strict /MT /LD facets.cpp /link /OUT:td_facets.dll`로 진행한다. 실행 도구는 새 임시 폴더에 원본 Java 대조군을 만든다. `javac.exe -J-XX:ActiveProcessorCount=2 -proc:none -encoding UTF-8`로 두 구현과 검사 코드를 함께 빌드하고 `java.exe -XX:ActiveProcessorCount=2 -Xmx760m`으로 순차 실행한다. 게임 서버나 GPU는 사용하지 않는다.

## 적용

시험용 JVM에 다음 두 옵션을 추가한다. 첫 경로는 빌드 결과의 절대 경로로, 두 번째 값은 검증한 DLL의 SHA-256으로 바꾼다. 빌드 환경에 따라 해시가 달라질 수 있다.

```text
-Dtd.river.facetsDll=<저장소 절대 경로>\build\native-drain\td_facets.dll
-Dtd.river.facetsSha256=<build/native-drain/results.json의 td_facets.dll 해시>
```

첫 배수망 계산에서 `Native river facets ready, SHA-256` 로그를 확인한다. DLL 경로를 지정하지 않으면 Java를 사용한다. DLL이 없거나 손상된 경우, 지정한 해시와 다른 경우, JNA 또는 CPU 지원이 없는 경우에도 Java로 돌아간다. 등록 중 복구할 수 없는 오류는 호출자에게 전달한다. 실험 설정 `-Dtd.river.vectorSteer=false`는 방향 선택을 Java에 맡기고 C++에서 경사면만 고른다.

## 결과 보존

배수망에서 나란한 8개 지점의 경사를 한꺼번에 계산한다. 방향을 정할 때는 기존 위치 기반 난수의 각도 기준과 내리막 방향의 상대 위치를 검사한다. 각도 경계, 반올림 오차가 영향을 줄 수 있는 값, 극단적인 높이는 기존 Java 식으로 판정한다. 물이 빠질 길을 찾는 순서, 수면 높이, 유량을 합산하는 순서는 바꾸지 않는다. 바다처럼 실제로 경사를 비교할 지점이 적은 영역은 배열을 복사하기 전에 Java 계산을 선택한다.

`build/native-drain/results.json`의 시간 배열은 기존 Java와 후보 순서다. 두 경로에서 배수망 생성부터 Java 배열 전달, 결과 수신까지 잰다. 유량 포함 시간과 강 지도 전체 시간은 별도로 기록한다. 네트워크 436건의 정수와 실수 비트, 지도 분류와 흐름, 네 유역의 정순·역순 강 모양과 강바닥을 비교한다. 7가지 폴백·예외 시험도 실행한다. 이 검사는 오프라인 비교이며 실제 게임의 초당 청크 수를 뜻하지 않는다.

같은 라이브러리에서 습지의 5×5 가중 평균도 처리한다. 25개 값의 누적 순서는 그대로 두고 가로 8개 열을 동시에 계산한다. JVM 옵션 -Dtd.wetland.nativeStencil=false로 습지 계산만 Java에 남길 수 있다. 습지 개별 시험과 서버 실측은 ENGINE_V4.md를 참조한다.
