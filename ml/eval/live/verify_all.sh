#!/bin/bash
# 도메인마다 한 프로세스로 문제를 확인한다. 사용: bash verify_all.sh types_a 결과폴더 [--only ...]
types=$1; out=$2; shift 2; mkdir -p "$out"
for d in shop fleet desk clinic; do python verify_cases.py "$types" "$out/$d.json" --domain $d "$@" > "$out/$d.log" 2>&1 & done; wait
