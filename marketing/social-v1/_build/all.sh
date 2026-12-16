#!/bin/bash
cd "$(dirname "$0")"
for n in "$@"; do ./make.sh $n 2>&1 | tail -1; done
