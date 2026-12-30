# 내리막 물길과 강변 비교

새 강 생성 방식의 가능성을 살펴보는 오프라인 실험이다. 설치된 모드와 저장된 월드에는 영향을 주지 않는다.

## 같은 지형에서 세 방식 비교

| 키 | 물길 | 물가 |
| --- | --- | --- |
| D | 시험용으로 고정한 길 | 현재 평야 보정 `OrogenySpillPolicy.fitPlains`과 기존 틈막이 |
| E | 골짜기를 찾아 옮긴 길 | 물이 닿는 곳에만 블록으로 틈막이 |
| F | E와 같은 길, 같은 수원 | 주변 지면의 높이를 다듬고 별도로 둑을 쌓지 않음 |

시험용 지형은 굽은 골짜기, 언덕, 분지, 물가의 홈, 구릉, 평지다. 3D 화면에는 폭 5칸인 예시를 표시한다. 별도 검사에는 지형의 굴곡과 방향을 바꾼 폭 3칸과 7칸도 포함한다. 같은 조건에서는 양끝과 수심을 고정한다. D는 일정한 폭의 직선 물길에 기존 보정만 적용한 대조군이다. 실제 Orogeny가 만드는 전체 강을 재현한 결과로 해석할 수 없다.

## 물길과 경사

`ValleyRoute.java`는 한 구간의 시작과 끝을 잇는다. 하류로 한 칸 갈 때 옆으로 최대 한 칸 움직이며 수원 높이는 유지하거나 한 칸 낮춘다. 지나치게 깊은 절개, 원지면보다 높은 물, 급한 굽이, 강변이 낮아 둑이 필요한 경로에 불리한 점수를 준다. 당장 가까운 최저점에 빠지지 않도록 끝까지 도달하는 후보를 비교한다. 폭은 동서 축에 수직인 각 단면을 기준으로 잰다.

`ValleyBanks.java`는 건물 터 보정에 쓰는 `StructureTerrain`과 `PlacementGeometry`의 원리를 참고했다. 지면이 허용 높이 안에 있으면 남긴다. 물가의 높이와 원지형이 다르면 강폭과 굽이, 주변 기복에 따라 보정할 거리를 조절한다. 멀어질수록 원지형으로 돌아간다. F에서도 물가를 메울 수 있으므로 별도 둑 블록 수와 메운 흙의 양을 함께 본다.

## 재현

이 작업본 최상위에서 Java 21과 로컬에 저장된 Gson, SLF4J를 사용한다.

```powershell
python -X utf8 -B tools/orogeny/route/run_routes.py
python -X utf8 -B tools/orogeny/route/pack.py
node tools/orogeny/route/test.mjs build/valley-sim/valley.html
```

결과는 `build/valley-sim`에 남는다. 첫 명령은 같은 지형과 물 갱신 규칙으로 비교하고 두 번째 명령은 외부 연결이 필요 없는 3D 화면을 만든다. 세 번째 명령은 Node.js 22 이상과 Edge로 화면 조작을 검사한다.

물길 중심의 높이는 물이 차지한 가장 높은 블록의 Y값으로 잰다. 기존 `BankFlowSimulation`을 사용해 5틱마다 한 번씩 물을 갱신한다. 화면은 100틱에 해당하며 400틱까지 강 밖 물과 물길 단절을 확인한다. 실제 게임의 물 갱신 순서, 동굴, 식생, 구조물과의 상호작용은 포함하지 않는다.

이 실험은 동쪽으로 흐르는 한 줄기의 유한한 구간만 다룬다. 실제 생성에 쓰려면 다른 방향, 합류점, 호수와 하구, 폭 변화, 서로 다른 순서로 생성한 청크 경계를 확인해야 한다. 서버 검사와 설치는 이 실험 범위에 포함하지 않는다.

## 수원 한 칸 내리기와 등고선 보정

이전 실험의 F를 기준으로 강변을 다듬은 모든 마른 칸과 상하좌우로 맞닿은 수원을 먼저 표시한다. 각 실험은 같은 원지형에서 시작하며 마지막에 누수를 가리는 별도 벽을 붙이지 않는다.

| 기호 | 적용한 내용 |
| --- | --- |
| F | 이전 강변 |
| U | 원래 마른 땅, 원래 수원 |
| G | 원래 마른 땅, 표시한 수원만 한 칸 낮춤 |
| H | G와 같은 위치에서 강바닥까지 한 칸 낮춤 |
| I | 필요한 주변 구간까지 낮추거나 옆길 탐색. 안전한 길이 없으면 원래 경로 유지 |
| K | 물길과 수심을 유지하고 처음 물이 넘는 곳을 찾아 주변 등고선에 연결 |
| L | I를 시도하고 남은 문제에 K 적용 |

선택한 K는 [Caltrans의 등고선 보정](https://dot.ca.gov/programs/design/lap-erosion-control-design/tool-1-lap-erosion-control-toolbox/tool-1f-6-contour-grading-and-slope-rounding)과 [미 연방도로청이 설명한 자연 하천의 굽이 단면](https://www.fhwa.dot.gov/engineering/hydraulics/pubs/09111/09111.pdf#page=73)을 참고했다. 강 안쪽은 완만하게, 바깥쪽은 더 짧게 원지형으로 이어 준다. 지면보다 높은 물이 옆으로 흘러나오면 처음 넘친 물가만 높이고 다시 계산한다. 이때 사용한 물 계산법은 평가에도 같게 쓴다. 별도 지형 검사는 입력을 바꾸며 실제 게임의 갱신 순서를 재현하지는 않는다.

위의 `run_routes.py`로 기준 자료를 만든 뒤 다음 명령을 실행한다.

```powershell
python -X utf8 -B tools/orogeny/route/run_edges.py
python -X utf8 -B tools/orogeny/route/run_edge_holdout.py
python -X utf8 -B tools/orogeny/route/pack_edge.py --best K --first rolling
node tools/orogeny/route/test_edge.mjs
```

`build/edge-sim/river-edge.html`은 F와 G와 K를 처음에 보여 준다. 두 번째 비교 방식은 목록에서 바꿀 수 있다. 수면이 다시 찬 칸은 실제 수원이 재생된 경우와 흐르는 물이 들어온 경우를 구별한다. `results.json`은 18개 조건을, `holdout.json`은 별도 30곳의 F와 K를 비교한다.
