#!/usr/bin/env bash
# Fetch the speech, wind and models for ride.py into $BENCH_HOME (about 700 MB). Safe to run again.
# Needs: python3 (3.12+), ffmpeg, unzip, a C compiler and make. RNNoise and DeepFilterNet (gen.py only) are not built here.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
: "${BENCH_HOME:?set BENCH_HOME to an empty folder outside the repository}"
mkdir -p "$BENCH_HOME"/{dl,data/aachen,data/tum,data/en,models}
cd "$BENCH_HOME"
get() { # sha256 file url
  echo "$1  $2" | sha256sum --check --status 2>/dev/null && return
  curl -fsSL --retry 6 --retry-delay 15 --retry-all-errors -o "$2" "$3" || { echo "could not download $3" >&2; return 1; }
  echo "$1  $2" | sha256sum --check --quiet
}
fleurs=https://huggingface.co/datasets/google/fleurs/resolve/main/data/ar_eg
get 787dc348725c0924ff58c8e379d4ef41a7e488dc2ab2990a0eba4a063856edb1 dl/ar_test.tar.gz $fleurs/audio/test.tar.gz & p1=$!
get af9b9aa3f99c39f90e7f8417f10f2f45a7f783441c6a27abfc2c1bededed4af1 dl/ar_test.tsv $fleurs/test.tsv & p2=$!
get 176ec501490eced2d6c1f89f4f0ddc7dfe799e649e5322f8ba49fe3ff50c8012 dl/en.tgz https://www.openslr.org/resources/31/dev-clean-2.tar.gz & p3=$!
get d32bfa809ce4ab759613ce1abab3027a4e5e428b2e972d65dce1f389114cc222 data/aachen/a.zip https://www.iks.rwth-aachen.de/fileadmin/user_upload/downloads/forschung/tools-downloads/wind_noise_database.zip & p4=$!
get 84c3382343c9f41aae55e60c52dba66d454f0b8a3ab9008e99ac2f201d084320 data/tum/t.zip https://zenodo.org/api/records/6687982/files/wind_noise_dataset.zip/content & p5=$!
get 6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1 dl/opus.tar.gz https://downloads.xiph.org/releases/opus/opus-1.6.1.tar.gz & p6=$!
for p in $p1 $p2 $p3 $p4 $p5 $p6; do wait "$p"; done
tar -C data -xzf dl/ar_test.tar.gz; tar -C data/en -xzf dl/en.tgz
unzip -qo data/aachen/a.zip -d data/aachen; unzip -qo data/tum/t.zip -d data/tum
if [ ! -d dl/gtcrn ]; then git clone -q https://github.com/Xiaobin-Rong/gtcrn dl/gtcrn; fi
git -C dl/gtcrn checkout -q 502ebfab64da7c4a9af78dcb9c6ceef1ebb01c73
if [ ! -d dl/dpdfnet ]; then git clone -q https://github.com/ceva-ip/DPDFNet dl/dpdfnet; fi
git -C dl/dpdfnet checkout -q 9bd9844a227bb6aa57e55588d8d0e961fcff1c46
dpdf=https://huggingface.co/Ceva-IP/DPDFNet/resolve/dd6818d00f50c836fed43a6243ebe49116de5964/onnx
get 4f0ee28935b4a32abecc717d745416976565834d839601acf43031094b4dc94c dl/dpdfnet/dpdfnet2.onnx $dpdf/dpdfnet2.onnx
get 899d4f23f3ff86edbffa8c537e4bcbdc49da1b4e84e0ef390611e0604a3b26cb dl/dpdfnet/dpdfnet8.onnx $dpdf/dpdfnet8.onnx
if [ ! -x dl/opus-1.6.1/opus_demo ] || ! grep -q -- --with-pic dl/opus-1.6.1/config.log; then      # engine.py needs position-independent code
  tar -C dl -xzf dl/opus.tar.gz
  (cd dl/opus-1.6.1 && ./configure -q --with-pic --enable-deep-plc --enable-dred --enable-osce --disable-shared --disable-doc && make -s -j"$(nproc)") > dl/opus-build.log 2>&1 || { tail -30 dl/opus-build.log; exit 1; }
fi
if [ ! -x venv/bin/python ]; then python3 -m venv venv; fi
venv/bin/pip install -q -r "$here/requirements.txt"
venv/bin/python - <<'PY'
from faster_whisper import WhisperModel, download_model
download_model('small', cache_dir='models', revision='536b0662742c02347bc0e980a01041f333bce120')
WhisperModel('small', device='cpu', compute_type='int8', download_root='models')
PY
echo "ready: $BENCH_HOME"
