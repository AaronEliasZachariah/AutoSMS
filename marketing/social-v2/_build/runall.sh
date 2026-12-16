#!/bin/bash
# usage: runall.sh name[:variant] ...  (2 parallel)
cd "$(dirname "$0")"
printf '%s\n' "$@" | xargs -P 2 -I{} bash -c 'n=${1%%:*}; v=a; [[ $1 == *:* ]] && v=${1##*:}; ./make.sh $n $v > /tmp/mk_$n-$v.log 2>&1; tail -1 /tmp/mk_$n-$v.log' _ {}
