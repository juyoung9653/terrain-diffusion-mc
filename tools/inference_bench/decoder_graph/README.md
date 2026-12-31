# FP16 지형 디코더에서 CUDA 계산 순서 재사용하기

실험 옵션이다. 기본 설정에서는 기존 디코더가 동작한다. 다른 모델이나 게임의 플레이어 월드에서 쓰기 전에 별도 서버에서 검증한다.

## 지원 범위

- Windows x64, Java 21, ONNX Runtime GPU 1.20.0, CUDA 12.8, cuDNN 9.8, 장치 0에서 시험했다. 빌드 예시는 RTX 5070 Ti의 `sm_120`을 사용한다. 다른 GPU와 드라이버의 출력 일치는 따로 확인한다.
- `inference.device=gpu`, `offload_models=false`, 기본 입력 버퍼 재사용, 256×256 한 장씩 입력하는 FP16 디코더를 대상으로 한다. CPU, 모델 교체 사용, 512 실험과 다른 모델에서는 활성화되지 않는다.
- 모델 파일의 SHA-256은 `af32fdd6955f15611c5fe4696f5a6c96dd008657b361f391db1c948739d125ee`여야 한다. 원본 모델을 그대로 사용한다. 게임 좌표, 시드, 생성 순서와 캐시 식별값은 바꾸지 않는다.

## DLL 빌드

이 문서와 `td_graph.cu`가 있는 폴더에서 실행한다. Visual Studio 2022의 **x64 Native Tools Command Prompt**에서 `powershell -NoProfile`을 열어 다음 명령을 실행한다. CUDA Toolkit 12.8을 설치하고 `CUDA_PATH`가 해당 버전을 가리키게 한다. 경로의 공백을 위해 PowerShell 문자열을 사용한다.

```powershell
$source = (Resolve-Path -LiteralPath '.\td_graph.cu').Path
$build = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
$header = Join-Path $build.FullName 'onnxruntime_c_api.h'
$url = 'https://raw.githubusercontent.com/microsoft/onnxruntime/v1.20.0/include/onnxruntime/core/session/onnxruntime_c_api.h'
Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $header
if ((Get-FileHash -LiteralPath $header -Algorithm SHA256).Hash -ne '573A117AE6B83EAD7F53DA6CEDAA0D7B7D9CDB45C0BA4726BAC9081E67696A82') {
    throw 'Unexpected ONNX Runtime header'
}
Push-Location -LiteralPath $build.FullName
try {
    & "$env:CUDA_PATH\bin\nvcc.exe" -std=c++17 --cudart static -arch=sm_120 -O3 -shared -I . -o td_graph.dll $source
    if ($LASTEXITCODE -ne 0) { throw 'CUDA compilation failed' }
    $dll = (Resolve-Path -LiteralPath '.\td_graph.dll').Path
    Write-Output $dll
} finally {
    Pop-Location
}
```

생성한 DLL은 검증할 서버의 전용 폴더로 복사한다. 소스 관리에는 `td_graph.cu`, 이 안내와 Java 파일 두 개만 포함한다. 빌드 중 임시로 쓰는 [Microsoft ONNX Runtime v1.20.0 C 헤더](https://raw.githubusercontent.com/microsoft/onnxruntime/v1.20.0/include/onnxruntime/core/session/onnxruntime_c_api.h)의 저작권은 Microsoft Corporation에 있으며 [MIT 라이선스](https://github.com/microsoft/onnxruntime/blob/v1.20.0/LICENSE)가 적용된다. 헤더, DLL, 중간 생성 파일을 저장소에 넣지 않는다.

## 실행과 확인

1. `pipeline/OnnxModel.java`와 `pipeline/CompactDecoder.java`를 포함해 모드를 빌드한다. 기존 CUDA용 ONNX Runtime 라이브러리와 게임의 JNA를 사용한다.
2. 검증용 서버의 JVM에 `"-Dtd.inference.decoderGraphDll=C:\td-test\td_graph.dll"`처럼 신뢰할 수 있는 DLL의 절대 경로를 지정한다. Gradle을 사용한다면 게임이 실행되는 Java 프로세스에 전달한다. 실험용 다른 옵션은 필요 없다.
3. 새로 계산한 타일에서 `CUDA decoder graph active, first inference took`를 확인한다. 최초 호출에는 메모리 할당과 계산 순서 기록이 포함된다. `OnnxModel.decoderGraphMetrics()`는 프로세스 전체의 세션 생성 수, 성공 호출 수, 성공 호출 시간 합계(나노초), 기존 방식으로 돌아간 횟수와 종료한 세션 수를 순서대로 제공한다. `calls()`가 2 이상이어야 반복 실행을 확인할 수 있다. 일반 실행으로 돌아간 기록은 `Using original decoder after CUDA graph failure`로 남는다.
4. 같은 시드, 좌표, 순서, 초기 캐시의 기존 실행과 출력 및 시간을 확인한다. 최초 호출과 이후 호출의 시간 차이, 종료 시점의 세션 수와 오류도 확인한다. DLL 옵션을 빼고 서버를 다시 시작하면 기존 경로로 돌아간다.

## 동작과 한계

Java 라이브러리 1.20.0은 CUDA 메모리에 직접 연결할 인터페이스를 제공하지 않는다. 이 후보는 같은 버전의 세션 주소에 접근해 C API로 [입출력 메모리를 고정](https://onnxruntime.ai/docs/performance/tune-performance/iobinding.html)한다. JVM 모듈 접근 제한과 라이브러리 버전이 바뀌면 다시 확인한다. 한 프로세스에 동일한 이름의 여러 ONNX Runtime DLL이 로드되는 환경은 지원하지 않는다.

[CUDA Graph 제약](https://onnxruntime.ai/docs/execution-providers/CUDA-ExecutionProvider.html#using-cuda-graphs-preview)에 따라 세션 하나당 전용 스레드 하나가 세션 생성, GPU 호출과 해제를 맡는다. 호출자는 기존 GPU 잠금을 유지한 채 결과를 기다린다. 담당 스레드는 이 잠금을 다시 요청하지 않는다. 호출자가 중단 요청을 받아도 진행 중인 GPU 작업이 끝날 때까지 기다리고 중단 상태를 복원한다. 실행을 강제로 끊는 시간 제한은 없다. 장치나 드라이버가 응답하지 않는 상황까지 복구할 수는 없다.

매번 입력의 네 조건 채널이 8×8 단위로 완전히 같은 비트인지 확인해 작은 배열로 전송한다. GPU는 정수 복사로 원래 입력을 복원한다. GPU 고정 입출력 공간은 세션당 1,589,504바이트다. 모델과 CUDA Graph 자체의 메모리는 별도다. 최초 추론과 5분 유휴 해제 후 재생성 시 지연이 생길 수 있다. 모델을 닫거나 유휴 상태로 해제할 때 담당 스레드에서 GPU 연결과 세션을 차례로 닫고 스레드를 종료한다.

세션 준비, 연산, 입력 형식 검사에서 복구 가능한 오류가 발생하면 해당 모델의 그래프 사용을 중단한다. 추론 중 오류는 원래 입력으로 일반 세션에서 다시 처리한다. 정상 반환된 유한한 수의 정확성은 별도 출력 비교로 검증해야 한다. 네이티브 프로세스 충돌이나 장치 장애는 이 복구의 범위를 벗어난다.
