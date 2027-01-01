#!/bin/bash
# a 4-minute video in three sizes at about YouTube's bitrates for H.264, single files with an index (5 s pieces), and its sound
set -e; mkdir -p media; cd media
for x in 240:426:250:133 480:854:900:135 720:1280:1900:136; do IFS=: read h w k tag <<< $x
ffmpeg -v error -y -f lavfi -i "testsrc2=s=${w}x${h}:r=30:d=240,noise=alls=12:allf=t" -c:v libx264 -preset ultrafast -b:v ${k}k -maxrate ${k}k -bufsize $((k*2))k -g 150 -keyint_min 150 -sc_threshold 0 -bf 0 -pix_fmt yuv420p -an -movflags +dash+global_sidx+default_base_moof -frag_duration 5000000 $tag.mp4 & done
ffmpeg -v error -y -f lavfi -i sine=440:d=240 -c:a aac -b:a 128k -ac 2 -ar 44100 -vn -movflags +dash+global_sidx+default_base_moof -frag_duration 10000000 140.mp4 & wait
ls -l
