#!/usr/bin/env bash
set -euo pipefail
out=feature/testlab/src/main/assets; mkdir -p "$out"
V="-f lavfi -i testsrc2=size=320x180:rate=25"
ffmpeg -y $V -f lavfi -i sine=frequency=440:sample_rate=48000 -t 10 \
  -c:v libx264 -pix_fmt yuv420p -c:a aac -b:a 64k -movflags +faststart "$out/tl_mp4_faststart.mp4"
ffmpeg -y $V -f lavfi -i sine=frequency=440:sample_rate=48000 -t 10 \
  -c:v libx264 -pix_fmt yuv420p -c:a aac -b:a 64k "$out/tl_mp4_moov_end.mp4"
printf '1\n00:00:01,000 --> 00:00:09,000\nTEST SUB\n' > "$out/tl_sub.srt"
ffmpeg -y $V -f lavfi -i sine=frequency=330:sample_rate=48000 -i "$out/tl_sub.srt" -t 10 \
  -map 0:v -map 1:a -map 2:s -c:v libx264 -pix_fmt yuv420p -c:a aac -c:s srt "$out/tl_mkv_srt.mkv"
ffmpeg -y $V -f lavfi -i sine=frequency=550:sample_rate=48000 -t 6 \
  -c:v libx265 -pix_fmt yuv420p10le -c:a eac3 -b:a 96k "$out/tl_mkv_hevc10_eac3.mkv"
ffmpeg -y $V -f lavfi -i sine=frequency=660:sample_rate=48000 -t 6 \
  -c:v libvpx-vp9 -b:v 300k -c:a libopus "$out/tl_webm.webm"
