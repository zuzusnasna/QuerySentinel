# LLM 수정안 평가 (ml/eval)

DB·백엔드 없이 로컬 Ollama 모델이 만드는 수정안의 품질을 재는 평가 세트입니다. 파이썬 표준 라이브러리만 씁니다.

```powershell
ollama serve                      # 이미 떠 있으면 생략
ollama pull qwen2.5-coder:7b
python -I ml/eval/run_eval.py --model qwen2.5-coder:7b            # 전체 10건
python -I ml/eval/run_eval.py --model qwen2.5-coder:7b --only c04,c05   # 일부만
python -I ml/eval/run_eval.py --model qwen2.5-coder:7b --lang en        # rationale 영어
```

- `cases.json`: 사례 10개(스키마, 기존 인덱스, 행 수, 쿼리, EXPLAIN, 허용되는 정답 조건).
- `run_eval.py`: 호출 → JSON 형식 확인 → 안전장치(`guard`, 백엔드 `SuggestionGuard`의 평가용 사본) → 정답 판정. 결과는 `results/`에 저장.
- 정답 판정은 규칙 기반이다. INDEX는 "대상 테이블 + 앞쪽 컬럼 순서"가 허용 목록과 맞고 기존 인덱스의 중복이 아니어야 하고, REWRITE는 정규식 조건을 쓴다. 실제 실측 검증은 M5 샌드박스가 한다.
- 사례 10개는 평가 전용이다. 파인튜닝 학습 데이터에는 쓰지 않는다(평가 오염 방지).

## 기준선 (2026-12-15, CPU/내장 GPU 환경, `temperature=0`)

| 모델 | 정답 | JSON 형식 | 가드 통과 | 평균 응답 |
|---|---|---|---|---|
| qwen2.5-coder:7b | 7/10 | 10/10 | 9/10 | 약 20초 |

맞힌 것: 인덱스 누락(c01), 복합 인덱스(c02, c07), 컬럼 순서(c03), JOIN FK(c06), OR 조건(c09), 그룹+범위(c10).
틀린 것(모두 "인덱스만 제안하는 습관"):
- c04 함수로 감싼 컬럼: `DATE(created_at)`에 인덱스를 만들려 함. 쿼리 재작성(`created_at >= … AND < …`)이 정답.
- c05 암묵적 형변환: 이미 있는 phone 인덱스를 또 만들려 함. 문자열 리터럴로 재작성이 정답.
- c08 이미 인덱스가 있고 저선택도: 불필요한 복합 인덱스를 제안. 정답은 캐싱(설명만).

## 알아둘 점

- **출력 길이 제한이 필수**: 처음에는 한국어 장문(`expected_improvement`)이 끝나지 않고 계속 이어져 10건 중 5건이 타임아웃/잘림이 났다. 프롬프트의 "각 필드 한 문장, 150자 이내"와 `num_predict=600`으로 해결. 백엔드 프롬프트 빌더에도 그대로 가져갈 것.
- 한국어 rationale도 길이 제한이 있으면 문제없이 동작(영어와 정답률 차이 없음).
- 첫 호출은 모델 로딩 때문에 30초 이상 걸릴 수 있다.
- 약점이 "재작성/인덱스 불필요 판단"에 몰려 있으므로, 프롬프트 개선(few-shot)과 파인튜닝(M7) 데이터에서 이 유형을 충분히 만드는 것이 우선이다.
