#!/bin/bash
cd "$(dirname "$0")"; mkdir -p ../out/images
for s in "land 1200 628 landscape-1200x628" "sq 1200 1200 square-1200x1200" "port 1200 1500 portrait-1200x1500"; do set -- $s
 for v in a b c; do node shot.js "img.html?s=$1&v=$v" ../out/images/img-$4-$v.png $2 $3 >/dev/null; done; done
