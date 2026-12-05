#!/usr/bin/env bash
# 編譯並執行 Stage 4。
#   ./run.sh 狗                 搜尋一次
#   ./run.sh --tree 有狗的動畫電影   顯示每個網站的子網頁樹
#   ./run.sh                    互動模式
#   ./run.sh test               執行離線測試
#   ./run.sh eval               Stage 6 評估：跑 eval/queries.txt，輸出 eval/results.csv、eval/prompts.txt
#   ./run.sh score              Stage 6 評估：讀標記好的 eval/results.csv，算 Precision@5
set -e
cd "$(dirname "$0")"
rm -rf out
javac -encoding UTF-8 -d out src/*.java
if [ "$1" = "test" ]; then
  javac -encoding UTF-8 -cp out -d out test/*.java
  java -cp out Stage4Test
elif [ "$1" = "eval" ]; then
  java -cp out Evaluate run "${@:2}"
elif [ "$1" = "score" ]; then
  java -cp out Evaluate score "${@:2}"
else
  java -cp out Main "$@"
fi
