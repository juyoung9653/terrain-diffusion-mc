# TD 3차 엔진과 Generator Accelerator 2

신규 지역의 지표 완성 속도는 2차 23.04청크/초에서 3차 38.15청크/초로 약 65.6% 높아졌다. 30개 목표는 두 번 통과했고 50·75·100개는 도달하지 못했다. 강과 구조물은 검사한 범위에서 일치했다. 싱글플레이에서 이동을 우선하면 3차와 Java 25 ZGC 조합을 권장한다. 첫 화면은 늦어졌고 식생 위치에는 편차가 있다. 설치본과 기본 브랜치는 그대로다.

- 전용 서버의 대량 요청은 GA2 없이 `-Dtd.engine.profile=server`를 권장한다. BCC는 가능할 때 세로 4개를 8개로 묶는다. 38.15는 프로그램에서 `SurfaceRegion.load`에 대상 청크를 전달하고 지표 완성까지 기다린 결과다. 단순히 서버 설정을 켜거나 플레이어가 이동했을 때 이 수치가 보장되지는 않는다.
- 설정을 생략하면 싱글플레이다. `-Dtd.engine.profile=single`과 같다. 싱글 내장 서버에서는 전용 서버 설정을 주어도 큰 큐브 묶음을 강제하지 않는다. 지원되는 TD 월드에서 전용 생성기를 기본으로 켠다. BCC가 실제 블록 채우기를 맡고 TD는 높이와 지형 조회를 처리한다.
- 싱글플레이의 이동 성능을 우선한 시험에서는 기존 Shenandoah 관련 설정 묶음을 `-XX:+UseZGC`로 교체했다. 메모리는 `-Xms3072M -Xmx12000M`로 유지했다. 이 옵션은 런처에서 선택해야 하며 모드가 자동 변경하지 않는다. 첫 진입 시간을 우선한다면 이번에 측정한 조합 중 2차와 기존 메모리 설정이 가장 빨랐다.
- 비교에는 2차와 같은 CUDA 디코더를 `-Dtd.inference.decoderGraphDll=...`로 지정했다. 세부 경로와 조건은 [2차 실측 기록](https://github.com/juyoung9653/terrain-diffusion-mc/blob/2ab0131/tools/orogeny/channel-v6/ENGINE_V2.md)에 있다. 설정만으로 해당 DLL이 설치되지는 않는다. 서버 계측에는 `-Dtd.inference.metrics=true`를 사용했다.

## 같은 신규 지역 1,600청크

| 조합 | 지표 완성 초 | 청크/초 | TPS | CPU % | GPU % | RAM GiB | VRAM MiB | GPU W | 8청크 전 높이 추가 초 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 2차 권장 2회 | 69.44 | 23.04 | 20.03 | 33.34 | 5.97 | 10.61 | 3430.50 | 41.73 | 4.58 |
| 3차와 GA2 1회 | 49.44 | 32.36 | 18.53 | 41.46 | 8.67 | 8.47 | 3264.00 | 48.33 | 11.06 |
| 3차 권장 2회 | 41.94 | 38.15 | 20.05 | 50.26 | 12.22 | 9.34 | 3257.00 | 55.54 | 4.94 |

- CPU는 서버 프로세스가 전체 논리 CPU에서 쓴 비율, RAM은 해당 프로세스의 최대 사용량이다. GPU 사용률과 전력은 그래픽 카드 전체 평균이고 VRAM은 카드 전체 최댓값이다. 컴퓨터 전체 소비전력은 측정하지 않았다.
- 본 비교는 외부 Java가 없는 조건이다. 3차 두 회차는 각각 38.24, 38.06청크/초였다. 2차 수치는 같은 위치와 조건으로 남겨 둔 두 건의 검증 결과다. 2차에서 지표 큐브를 바로 요청한 별도 실험은 31.70청크/초였지만 반복 시험이 실패했다.
- 전용 서버에서 2차의 기본 청크 FULL은 평균 35.85초였다. 3차는 기본 청크가 완성되는 대로 큐브를 요청한다. 마지막 큐브 요청까지 GA2 없이 38.59초, GA2 추가 시 34.08초가 걸렸다. 이 시간에는 앞서 진행한 큐브 작업과 마지막 요청 등록도 포함된다. 이후 기다린 시간은 각각 3.35초와 15.36초다.
- 50청크/초는 같은 구역을 32초 안에 끝내야 한다. 75개는 21.33초, 100개는 16초다. 현재는 마지막 큐브 요청 전부터 이 세 기준을 모두 넘는다. 50개에 도달하려면 전체에서 약 9.94초를 더 줄여야 한다. 이 값은 계산한 목표이며 하드웨어의 이론적 한계가 아니다.
- 다른 Java 프로그램과 겹친 두 시험의 결과는 각각 22.57청크/초, GA2 추가 시 25.86청크/초였다. 그때 GPU 사용률은 46.40%와 96.21%로 달라서 성능 비교에서 제외했다.
- 지표 완성은 기본 청크, 지면과 수면 및 그 아래 한 단과 위 두 단을 덮는 큐브 6,636개가 모두 FULL이고 청크와 엔티티가 틱을 처리하는 시점이다. 세로 전체는 앞 8청크, 904큐브만 추가로 확인했다. 1,600청크 전 높이의 초당 생성량은 측정하지 않았다.
- 마인크래프트 1.21.1, NeoForge 21.1.264, Java 21, RTX 5070 Ti, CUDA FP16, C2ME 0.4.0-alpha.0.124, BCC 0.1.10. 동일한 239개 모드와 설정을 복사했다. GA2 시험에만 공식 2.1.1.304 한 파일을 더했다.
- 시드 `-5135893271171433082`, Orogeny v6 배율 5, 지형 설정 1, 숲 생태계 사용. 청크 (-264, -248)부터 40×40을 같은 순서로 요청했다. 각 서버는 새 사본에서 기동했다. 디스크 저장이 꺼진 상태에서 AI 중간 결과, 지형과 강을 비우고 대상 청크가 비어 있음을 확인했다. 기존 계산이나 사전 생성 없이 매번 AI 구역 472개를 계산했다. 한 요청 안에서 새로 만든 값은 공유한다. 서버 시작과 모델 로딩은 제외했다.

## 어디서 기다렸나

| 조합 | AI 호출 초 | 지형 후처리 초 | 배수망 초 | 강 경로 초 | 강 깎기 초 | 큐브 작업 초 | AI가 후처리를 기다린 초 | 네 작업 동시 실행 초 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 3차와 GA2 | 6.59 | 10.06 | 7.37 | 0.34 | 2.24 | 17.36 | 3.62 | 0.000 |
| 3차 첫째 | 6.88 | 10.24 | 7.78 | 0.36 | 2.62 | 14.23 | 3.39 | 0.000 |
| 3차 둘째 | 6.91 | 11.07 | 7.36 | 0.33 | 2.57 | 14.13 | 3.55 | 0.000 |

- AI 호출에는 자료 전송과 장치 응답이 포함된다. GPU에서 실제로 계산한 시간만 떼어낸 값은 아니다. 네 작업은 AI 호출, 지형 후처리, 강 깎기, BCC 큐브 실행을 뜻한다. 배수망과 강 경로는 별도 집계다. 동시에 실행한 시간은 중복되므로 열을 더하면 안 된다. 큐브 실행 시간은 작업자가 한 명 이상 실행하던 시간이다.
- 3차 두 번을 합쳐 BCC 큐브 작업 59,071건의 대기 합은 1,469.31초, 실행 합은 193.56초였다. 건당 평균 대기 24.87ms, 실행 3.28ms다. GA2 추가 1회는 28,889건, 건당 대기 39.46ms, 실행 4.40ms였다. 실행 시간에는 작업 안에서 기다린 시간도 포함된다. 큐브 한 개가 여러 단계에 참여하며 이 수가 완성된 큐브 수는 아니다.
- AI 요청 70건의 대기 합은 회차당 평균 50.91초, 모델 잠금 대기는 회차당 0.35ms였다. 지형 입력 읽기 1.76초, 강 입력 읽기 6.42초는 AI 호출과 일부 겹친다. 모델 잠금을 없애는 것만으로 얻을 수 있는 시간은 작다.
- 다음 타일을 읽으면서 앞 타일을 마무리한 시간은 평균 2.23초였다. AI 호출과 지형 후처리가 겹친 시간은 평균 1.80초, 지형 후처리와 큐브 작업은 2.88초, AI 호출과 큐브 작업은 0.33초였다. 네 작업이 전부 겹친 시간은 두 번 모두 0초였다. 외부 부하가 있던 시험 한 번에서 0.032초를 관측했다. 어느 지역이 동시에 실행됐는지까지는 계측하지 않았다.
- 기존 실행 표본에서 서버 스레드 3,591개 중 2,302개가 BCC 우선순위 조회에 걸렸다. 같은 청크만 보는 요청을 좌표로 묶어 기존 거리 계산에 넘긴다. 3차 실행에서 회차당 평균 약 6억 8,877만 번의 후보 비교를 줄였다. 실제 BCC의 24,000회 대조에서 결과가 같았다. 넓은 플레이어 시야는 기존 처리를 쓴다.
- 여러 지역의 지형 중심부와 강 주변 계산을 독립 작업으로 분리했다. 최대 두 타일이 진행되고, AI 요청과 최종 월드 반영은 원래 순서를 따른다. 강이 없는 15개 타일은 주변 지형 후처리를 생략했다. 지형 타일 70개 중 55개에서 주변을 처리했다. 동시 작업 수를 늘려도 초기 청크가 빨라진다는 근거는 없었다.

## 지형과 기존 월드

- 2차 반복 실행과 대조한 409,600곳의 지면 높이, 강바닥, 수위, 바이옴, 흐름 방향, 폭, 중심선과의 거리, 호수와 하구 표시는 두 조합 모두 차이 0건이다. 물 흐름 4,402곳의 누락과 차이도 0건이다. 저장된 5,085청크의 상태, 구조물 12개의 시작점과 조각 범위가 일치했다.
- 풀과 고사리는 2차 244,895~245,355개, 3차 244,970~245,477개, GA2 추가 245,093개였다. 나무줄기 계열은 각각 3,556~3,568개, 3,583~3,584개, 3,586개였다. 물속 반 블록은 기존 1,677~1,679개, 새 조합 모두 1,678개다.
- 4×4청크씩 100구역으로 나누었을 때 두 회차 사이 풀·고사리 수의 구역별 절대 차이는 2차 평균 23.58개, 3차 30.21개였다. 나무줄기 계열은 2.30개와 1.69개였다. 두 종류 중 하나라도 전혀 없는 구역은 없었다. 지면 바로 위 블록이 달라진 위치는 2차 86,647곳에서 3차 165,252곳으로 늘었다. 두 번씩의 관찰이므로 편차가 커진 원인을 확정할 수 없다. 총량 감소는 관측되지 않았으나 배치가 그대로라고 할 수 없다.
- 지하 단면과 지표 블록은 기존끼리도 달랐다. 생성 해상도와 기능을 줄이지 않았지만 모든 블록이나 모든 시드의 품질이 동일하다고 판정하지 않았다.
- 고정 입력 8개 타일의 생성 결과와 44개 모델·기후 요청 순서, 동굴 판정 524,288곳이 일치했다. 습지·해안 1,500,948곳, 배수망 입력 344종도 원본과 같았다. 배수망 계산은 바다에서 63.14→3.43ms, 해안에서 75.90→44.52ms였고 경사면은 91.36→93.69ms로 느려졌다.
- 강 순서를 점검하기 위해 같은 고도와 기후를 넣고 네 지역을 순방향과 역방향으로 계산했다. 두 엔진의 배수망, 호수, 강과 물 흐름 30,654,608바이트가 모두 일치했다. 한 계곡의 고정 입력 실험이다.
- 기존 18회 기록에서 같은 입력인데 AI 결과가 달랐던 중간 단계는 36개 그룹 중 5개와 61개 중 2개였다. 한꺼번에 계산하는 장수까지 같으면 차이는 사라졌다. 요청 순서에 따라 남는 장수가 다르다. 기존의 서로 다른 결과를 모두 한 값으로 고정할 수 없어 현재 월드에는 묶음 순서를 바꾸지 않았다. 모든 이동 순서에서 동일한 강이 나온다는 보장은 아직 없다.
- 저장 형식과 생성 설정은 변경하지 않았다. 실제 플레이 월드에서 구간 연결이나 장기 호환성을 직접 시험하지 않았다.

## GA2 비교와 채택 판단

- [정식판](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/releases/tag/v2.1.1)의 NeoForge 1.21.1용 2.1.1.304를 공식 해시로 확인했다. [CurseForge에 표시된 베타](https://www.curseforge.com/minecraft/mc-mods/generator-accelerator/files/9551894)보다 최신이다. [라이선스](https://polyformproject.org/licenses/shield/1.0.0)에 따라 배포 파일은 시험 사본에서만 실행했고 코드와 바이너리를 TD에 넣지 않았다.
- GA2는 Fast Noise를 끄고 C2ME 일부 처리를 대체했다. TD·BCC 지표 처리와 Featurify 바이옴 처리가 겹쳐 GA2의 GPU 지표·바이옴 기능이 비활성화됐다. 일부 구조물 배치도 꺼졌다. 조명 초기화 뒤 블록이 들어온 구역을 다시 등록했다는 경고 6건이 있었다. 최종 조명이 틀렸다는 뜻은 아니다. GA2가 TD의 AI 지형을 OpenCL로 계산했다는 실행 근거도 없다.
- BCC에는 빈 큐브를 건너뛰는 경로가 있다. 얼어붙은 바다와 침식된 악지, 물과 용암이 남을 수 있는 영역은 유지해야 한다. 구조물은 배치 위치와 난수 순서를 유지하고 범위 밖의 지형 검사만 줄였다. 지표 규칙과 조명 교체는 경계 출력이 확인되지 않아 채택하지 않았다.
- 별도 바이옴 시제품은 경계 좌표 계산만 공유한다. 실제 바이옴 선택 144,000곳, 거리 값 1,152,000개가 일치했고 계산 중앙값은 107.11→49.37ns였다. BCC 작업자 표본 6,126개 중 253개가 해당 조회였다. 모드 연결 부하와 전체 성능 향상은 검증 전이므로 시제품에만 남겼다.
- GPU에 추가로 고정한 중간 모델은 4장 처리 중앙값이 32.91→28.28ms였다. 58회 실행에서 약 0.27초 절약할 것으로 추정되지만 세션 시작만 1.56초가 걸렸다. 기존 최종 디코더만 GPU에 유지했다. 추론 장치를 중간에 바꾸면 수치가 달라질 수 있어 자동 전환은 적용하지 않았다.

## 싱글플레이 최초 진입과 이동

동일한 복제 월드, 카메라, 모드, 드라이버, 셰이더와 게임 설정으로 회차당 한 번 관찰했다. 2560×1440, 60 FPS 제한, Photon 셰이더, Java 25다. 실제 플레이 월드를 열지 않았다. 싱글플레이는 기존 FPS 시험용 월드를 복사해서 측정했으므로 신규 지역 대량 생성 수치와 합치지 않는다.

| 조합 | 월드 열기부터 첫 클라이언트 관측 초 | 시작 25큐브 초 | 순간이동 수신 초 | 도착 중앙 큐브 초 | 도착 25큐브 초 | 순간이동 TPS | 순간이동 FPS |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2차 | 40.63 | 58.82 | 6.12 | 7.17 | 미확인 | 12.13 | 48.06 |
| 3차 | 50.39 | 65.88 | 5.07 | 6.17 | 미확인 | 13.52 | 45.52 |
| 3차 ZGC | 62.05 | 70.96 | 4.98 | 6.21 | 7.36 | 13.60 | 58.71 |

| 조합 | 서버 구간 | 블록/초 | 비행 TPS | 비행 FPS | 가장 긴 틱 간격 초 | 중앙 큐브 미준비 틱 | 60초 FPS | 하위 1% FPS | 50ms 초과 프레임 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 2차 | 10/10 | 57.81 | 18.34 | 48.37 | 4.03 | 321/549 | 49.35 | 4.92 | 15 |
| 3차 | 10/10 | 55.92 | 14.51 | 46.34 | 7.84 | 358/449 | 45.47 | 3.59 | 32 |
| 3차 ZGC | 10/10 | 57.78 | 20.00 | 59.59 | 0.22 | 0/599 | 59.43 | 31.79 | 2 |

- 설정상 45초 준비 후 60초를 측정했다. 관전 모드에서 최초 위치를 맞추고 순간이동을 한 번만 했다. 클라이언트의 위치를 30초간 자동 조정해 Y384에서 약 1,731블록을 이동했고 게임의 정상 위치 전송을 사용했다. 키보드로 비행한 시험은 아니다.
- 25큐브는 플레이어 높이에서 5×5칸을 처음 모두 확인한 시점이다. 지표나 전체 높이의 완성을 뜻하지 않는다. 미확인은 이동 전에 모두 준비된 시점을 관측하지 못한 경우다. 순간이동 구간은 서버의 이동 호출부터 비행 출발까지, 비행 구간은 서버의 출발부터 도착까지다.
- 본 비교의 2차와 3차는 양쪽 모두 서버 경로 10구간을 통과한 회차다. 비교에서 제외한 2차의 앞선 회차는 서버의 틱 관측이 8.61초 동안 비어 비행 경로 50~60%가 서버 기록에 없다. 클라이언트는 이 구간에서 60회 관측됐고 서버는 뒤늦게 355블록을 따라잡았다. 이동 중 끊김을 FPS 하나로 판단할 수 없다.
- 메모리 상한 12,000MiB, 최초 3,072MiB, 같은 시야 32청크와 시뮬레이션 13청크를 썼다. 기본 실행은 기존 Shenandoah 설정이다. ZGC 시험은 설치 설정 변경 없이 Java 25의 `-XX:+UseZGC`로 기존 메모리 정리 관련 옵션 묶음을 교체했다. 셰이더 관련 Veil 경고가 기본 두 회차 모두 있었다. 싱글플레이에서 전체 프로세스의 CPU·RAM 사용량은 수집하지 않았다.

| 조합 | 첫 프레임 초 | 60초 TPS | GPU % | 최고 VRAM MiB | GPU W | 가장 긴 프레임 ms |
|---|---:|---:|---:|---:|---:|
| 2차 | 50.47 | 17.18 | 29.19 | 8003 | 85.06 | 1607 |
| 3차 | 55.43 | 15.77 | 26.05 | 8050 | 81.18 | 1866 |
| 3차 ZGC | 66.47 | 18.38 | 31.65 | 8106 | 92.81 | 88 |

- 3차와 ZGC를 함께 사용한 회차에서는 비행 중 서버가 기록한 599틱 모두에서 플레이어 높이 주변 25개 큐브가 준비되어 있었다. 비행 중 가장 긴 틱 간격은 0.22초였다. 최초 프레임은 2차보다 16.00초 늦었다. 60초 평균 FPS와 하위 1%는 시간 구간별 원본 프레임 기록으로 계산했다.
- 3차 기본 설정의 가장 긴 프레임 간격은 1,866ms였고 해당 프레임 렌더링에 기록된 GPU 시간은 8.18ms였다. 긴 멈춤이 발생한 원인을 이 수치만으로 확정할 수는 없다. ZGC로 바꾸면서 기존 메모리 정리 방식과 부가 설정이 함께 바뀌었고 2차와 ZGC를 조합한 시험은 하지 않았다. 따라서 3차 코드만으로 FPS가 올랐다고 해석하면 안 된다.
- 정식 비교는 `base03`, `final01`, `zgc02` 각 한 번이다. 화면이 비활성 상태였던 `zgc01`은 제외했다. 모든 유효 회차의 게임 종료 코드와 화면 유효성, 실제 서버 경로, 플레이어 도착 좌표를 확인했다. 한 번씩의 결과로 모든 월드에서 같은 효과를 보장할 수 없다.

## 검증 기록

- 3차 코드 `6118983`, 검증한 테스트 빌드 SHA-256 `69d1aec9543a0383b9def06708b8cc0b82787e52b10d58c46b0658525480b97e`. 두 서버 검증 기록과 빌드가 같은 소스인지 확인했다.
- 비교 대상 2차 코드 `2ab0131`. 이번 실험에서 관리 브랜치만 변경했고 모드 설치, 기존 월드 수정, 기본 브랜치 병합은 하지 않았다.
- `Engine33OrderedGraphWaveQuietLargeLand` 결과 SHA-256 `b6b495b05ed96c0d4b8dee959d70d568bbd88143216306ffac9e6318198e6966`
- `Engine33OrderedGraphWaveQuietLargeLand2` 결과 SHA-256 `2250adea780964efe74274fd6c47416ba612a4f30d9ccbc8fe8df82f0b43a2f5`
- `Engine33OrderedGraphWaveQuietWithGALargeLand` 결과 SHA-256 `61b9e870c2a5cc38e1000f5ef023d64389e5b0e1706e74fbfb186878ba9dccba`

## GA2 소스 조사와 근거

2026년 12월 31일에 [공개 저장소](https://github.com/DenisMasterHerobrine/GeneratorAccelerator)의 1.21.1 기본 브랜치 `dev/1.21.1/2.0`을 확인했다. [최신 커밋](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/030ab9a50cee7a2e34271d5aea60d0990f9bac20)은 `030ab9a50cee7a2e34271d5aea60d0990f9bac20`이고 [2026년 12월 21일 릴리스 v2.1.1](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/releases/tag/v2.1.1)도 같은 커밋이었다. 아래 링크는 이 버전으로 고정했다. 1.20.1과 26.1.2는 별도 브랜치다. 이 설명은 1.21.1에 한정하며 코드를 읽은 결과다. 격리 서버에서 확인한 실제 동작은 앞의 실측 부분을 참조한다.

## CPU와 GPU가 작업을 나누는 기준

- 기본 설정은 OpenCL 사용과 차원별 CPU 대조 검사를 켠다. GPU가 쓸 지역 저장 공간의 기본 기준은 장치 메모리의 25%다. 실제 예산은 공유 메모리와 Java 힙 조건에 따라 낮아질 수 있다. 자동 선택 대상은 배정밀도 계산이 가능한 장치다. [기본 설정](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/GpuConfig.java#L24-L35), [장치 선택과 준비](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/Gpu.java#L169-L197), [사용량 조정](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L657-L672)
- GPU가 처리할 수 있는 새 청크에만 바이옴과 지형 계산을 맡긴다. 이전 청크와 섞어야 하거나 다른 모드가 바꾼 처리 과정과 충돌하면 원래 생성기로 돌린다. GPU 변환이 불가능한 밀도 함수나 청크별 상태가 남을 때도 지원 경로가 제한된다. 표면도 조건을 만족하면 묶음으로 처리한다. [생성기 연결](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/mixin/gpu/GpuGeneratorMixin.java#L21-L49), [새 청크 조건](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/GpuSteps.java#L152-L154), [변환 조건](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L418-L499), [표면 처리](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/surface/SurfaceBatches.java#L19-L30)
- 기본 GPU 응답 제한은 400ms다. 집계 대상 64회 중 늦은 응답이 5회 이상이면 작업 종류별로 잠시 CPU에 맡긴다. 기본 중단 시간은 2초부터 두 배씩 길어지며 최대 30초다. 유리하다고 판단할 때는 표면 작업부터 덜어낸다. 늦은 응답을 세는 기준에 지역 준비 대기와 JVM 정지에 대한 예외가 있다. [응답 제한](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L1146-L1251), [일시 중단과 재개](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L1315-L1417)
- GPU가 처리 중인 지역이 충분히 많거나 다음 묶음을 기다리는 청크가 차면 CPU가 새 요청을 바로 맡는다. 지역별 기본 대기 기준은 200ms다. 처리 시간이 이를 초과하면 동시에 맡기는 지역 수의 상한을 반으로 낮추고, 100ms 미만이면 하나 늘린다. 고정 비율 배분을 사용하지 않는다. [대기열과 지역 수 조절](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L1419-L1495), [CPU로 돌리는 경로](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/GpuSteps.java#L182-L257)

## 연속 처리와 우선순위

- 구조물 정보가 확정된 청크에서는 바이옴 단계가 끝나자마자 GPU에 지형 계산을 요청할 수 있다. 이웃 청크의 바이옴을 기다리는 동안 계산하고 다음 단계에서 사용 가능성을 다시 검사한다. 표면 준비를 기다리는 시간에는 CPU 작업 스레드를 붙잡아 두지 않는다. [지형 선행 요청](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/GpuSteps.java#L365-L392), [표면 준비 후 작업 재개](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/scheduling/ParallelSteps.java#L132-L145)
- 같은 지역의 청크를 기본 최대 64개씩 묶고 기본 4개 묶음용 버퍼를 둔다. 앞선 묶음이 실행 중이거나 작업 스레드 대기열이 길면 작은 묶음을 최대 1ms 더 모은다. 완료한 지역부터 오래 기다린 요청을 처리한다. 장치 전용 스레드에서 여러 OpenCL 대기열로 다음 계산과 앞선 결과의 확인·읽기를 겹친다. [묶음 실행 조건](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L2054-L2088), [묶음 버퍼 수](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuWorldgen.java#L2297-L2298), [장치 작업 대기열](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/runtime/GpuDevice.java#L16-L79)
- 실행 가능한 단계 중 청크 우선순위가 높은 작업부터 시작한다. 표면·동굴·장식·구조물 단계 등을 병렬화하되 동시에 쓰는 영역은 보호한다. C2ME나 Moonrise가 청크 시스템을 맡으면 전용 메일박스 스레드 설정을 무시한다. [우선순위](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/scheduling/StepLane.java#L16-L27), [설정과 적용 제한](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/scheduling/SchedulingConfig.java#L31-L62)
- 저장 작업은 같은 입출력 스레드에서 한 차례에 최대 256건을 이어서 처리한다. Chunky의 새 요청 수는 16개 논리 프로세서당 300개를 기준으로 높이·메모리와 저장·제거 지연에 따라 제한한다. 이것은 청크 미리 생성 설정이다. [입출력 연속 처리](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/storage/IoDrain.java#L10-L32), [Chunky 요청 조절](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/compat/chunky/ChunkyRequests.java#L17-L53)

## 조명

- 조명 변경 순서를 지키고 빛이 줄어드는 계산을 끝낸 뒤, 밝아지는 작업 중 큰 묶음만 GPU에 맡길 수 있다. CPU 보조 스레드로 구역을 나누는 경로도 있다. GPU 계산 중 블록 팔레트가 변경되면 결과를 버리고 CPU에서 처리한다. [조명 순서](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/parallellight/ParallelLight.java#L17-L48), [GPU 적용 조건](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/light/GpuLight.java#L58-L92)
- 묶음 기준은 기본 4,096점이고 하늘빛 한 건을 1점, 블록 빛 한 건을 16점으로 센다. 빛 종류마다 처음 6회는 양쪽을 번갈아 측정하고 이후 최근 건당 시간 중앙값으로 결정한다. 양쪽 실측치가 있으면 32회마다 반대 경로를 점검한다. 작업이 이어지는 중 256건 미만의 작은 조명 갱신은 기본 최대 1ms 더 모을 수 있다. [실측으로 처리 방식 선택](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/light/GpuLight.java#L118-L195), [작은 작업 모으기](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/light/LightTasks.java#L40-L52)
- 소스에는 조명 호환 조건과 GPU 자체 검사가 있다. Better Cubic Chunks의 세로 큐브 경계에서 같은 결과가 나오는지는 별도 검사가 필요하다. [다른 모드의 조명 수정 감지](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/compat/HookTargets.java#L406-L408)

## 지형과 표면 규칙 컴파일

- 밀도 계산을 열·셀·2차원 격자·개별 지점으로 나누고, 중간 표현에서 JVM 실행 코드를 만든다. 지원되지 않는 계산은 원래 처리 경로로 돌아갈 수 있다. 일부 세부 노이즈를 빼는 선택 설정은 기본 0이며 값을 올리면 지형이 달라질 수 있다. [밀도 설정](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/dfc/DfcConfig.java#L35-L73), [밀도 처리와 예외](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/dfc/pipeline/Compiler.java#L118-L208), [JVM 코드 생성](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/dfc/codegen/ProgramCompiler.java#L27-L92)
- 표면 규칙은 원래 검사 순서를 지킨다. 바이옴별로 이미 알 수 있는 조건을 미리 풀고 같은 결과의 규칙에 실행 코드를 공유한다. 태그가 바뀌면 다시 확인한다. 실행 코드 생성이 실패하면 규칙 해석기를 쓴다. 깊은 층의 규칙이 전체 구역에 같은 블록을 낸다고 판정할 수 있을 때만 묶어서 적용한다. [바이옴 조건 공유](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/surface/compile/SurfaceProgram.java#L105-L132), [실행 코드 생성과 대체 처리](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/surface/compile/SurfaceCompiler.java#L21-L60), [깊은 층과 구역 처리](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/surface/SurfaceConfig.java#L23-L32)

## 공기 생략, 구조물 일부 배치와 바이옴 조회

- **공기 생략**은 밀도 계산용 셀 단위로 적용한다. 여덟 모서리의 보간값 범위와 이후 연산을 따져 셀 전체에 고체가 없고 대수층도 물이나 용암을 만들지 않을 때만 블록 쓰기를 건너뛴다. 범위를 확정할 수 없으면 블록별 계산을 유지한다. 이 판정만으로 16×16×16 큐브의 구조물·조명까지 건너뛸 수는 없다. [밀도 범위](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/dfc/analysis/CellBounds.java#L15-L32), [유체 확인](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/aquifer/CellAir.java#L64-L92), [쓰기 생략](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/dfc/runtime/FastFill.java#L183-L245)
- **구조물 일부 배치**는 여러 청크에 걸친 구조물의 각 블록을 변환한 위치로 먼저 판정한다. 현재 배치 범위 밖의 블록은 값 복사와 후속 처리를 생략한다. 중력으로 높이가 바뀌면 가로 위치만 먼저 검사한다. 전체 목록이 필요한 규칙은 별도 처리하며, 모르는 규칙이나 블록 처리 순서에 따라 난수가 달라지는 경우에는 원래 경로를 쓴다. 구조물 시작점이나 크기를 바꾸지 않는다. [적용 원리](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/structure/TemplatePlacement.java#L39-L61), [예외와 좌표 검사](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/structure/TemplatePlacement.java#L148-L225), [NeoForge 호출부](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/mixin/structure/StructureTemplatePlaceNeoMixin.java#L14-L37)
- **바이옴 조회**는 기후 검색 트리를 배열로 펼쳐 탐색 순서와 동점 처리를 유지한다. 지원하는 기본 바이옴 소스에서는 기후 계산과 검색도 합친다. 생성 구역 밖의 같은 4블록 격자 좌표를 반복 조회할 때는 월드별로 답을 저장한다. 위치만으로 결정되는 것으로 확인한 소스에 한정하고, 같은 거리의 후보가 여럿이면 직전 검색 결과에 따라 답이 달라질 수 있어 저장하지 않는다. TD의 별도 바이옴 분류에 자동 적용된다는 근거는 확인하지 못했다. [검색 순서](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/biome/FlatClimateTree.java#L13-L26), [기후와 검색 결합](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/mixin/biome/BiomeSourceLookupMixin.java#L12-L35), [저장 조건과 동점 제외](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/biome/BiomeAnswers.java#L111-L173)

## 변경 기록 및 적용 판단

- [v2.1.0 변경 기록](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/releases/tag/v2.1.0)에 입출력 연속 처리, 작은 조명 묶음 대기, Chunky 요청 수 조정이 있다. [v2.1.1 변경 기록](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/releases/tag/v2.1.1)에는 다른 모드의 노이즈를 기본 노이즈로 잘못 대체한 문제와 일부 메모리 누수 수정이 있다. 2.1.1 페이지에는 이전 버전의 설명도 함께 실려 있다.
- 관련 변경은 [GPU 조명과 대수층 08251c82](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/08251c8294a50a55e67b1c1e96104160e2a67662), [조명 최적화 25b31ed2](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/25b31ed2e29e27d2b7377552881dd5e911f2ddf2), [GPU 지연 개선 af175e98](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/af175e988b07de52c86d85dd85720082638b542d), [입출력과 장식 작업 835ba10c](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/835ba10c49d3a4554889599f7452e5af94649ccf), [GPU 호환 9f97666a](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/9f97666a55a7b4a67a392616c1469f2223cfe44c), [다른 노이즈 모드 호환 수정 363c83bf](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/commit/363c83bf764f2bc1fe4ce5d0cf99c532fa96a085)에서 추적했다.
- 이 프로젝트의 `TerrainDiffusionChunkGenerator`는 Minecraft 기본 생성기의 하위 클래스이며 `TerrainDiffusionDensityFunction`은 강과 AI 고도 자료를 읽는다. GA2의 월드 로드 때 [GPU 사전 준비](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/Gpu.java#L182-L197)는 정확히 기본 생성기인 경우에만 실행된다. [첫 청크 요청 때 준비](https://github.com/DenisMasterHerobrine/GeneratorAccelerator/blob/030ab9a50cee7a2e34271d5aea60d0990f9bac20/common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/gpu/Gpu.java#L208-L240)는 별도 경로라 사전 준비 조건만으로 전체 비활성화를 단정할 수 없다. 공개 파일명에서 Terrain Diffusion, Orogeny, Better Cubic Chunks의 전용 연결부는 찾지 못했다.
- 현재 프로젝트에 먼저 시험할 만한 방식은 기존 AI 요청 순서를 유지하면서 독립적으로 실행할 수 있는 후처리와 저장 작업을 연속 처리하는 것이다. GPU 대기가 길 때 CPU가 같은 AI 모델을 대체하는 방식은 결과 일치부터 검증해야 한다. 조명은 세로 큐브 경계와 주변 광원 변화에 대한 검사, 규칙 컴파일은 좌표·고도·물·바이옴 결과의 원본 대조가 필요하다. GA2의 설정값을 이 프로젝트의 목표치로 간주할 근거는 확보하지 못했다.
