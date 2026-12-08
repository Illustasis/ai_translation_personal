#!/usr/bin/env bash
TOKEN="$1"; REPO="Illustasis/ai_translation_personal"; OLD="$2"
sleep 15
for i in $(seq 1 70); do
  r=$(curl -s -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" "https://api.github.com/repos/$REPO/actions/runs?per_page=1")
  out=$(printf '%s' "$r" | python3 -c '
import sys,json
try:
    d=json.load(sys.stdin); w=d["workflow_runs"][0]
    print(w["status"], w["conclusion"] or "-", w["id"])
except Exception: print("parse_error","-",0)')
  set -- $out
  if [ "$3" = "$OLD" ]; then echo "[$(date +%H:%M:%S)] 等新 run…"; sleep 10; continue; fi
  echo "[$(date +%H:%M:%S)] $1 $2 run=$3"
  if [ "$1" = "completed" ]; then echo "RUN_ID=$3"; echo "CONCLUSION=$2"; break; fi
  sleep 12
done
