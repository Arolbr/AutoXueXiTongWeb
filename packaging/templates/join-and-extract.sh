#!/usr/bin/env bash
# 合并 GitHub Release 分卷并解压（Linux / macOS）
set -e
cd "$(dirname "$0")"
parts=(SuperStarWeb-portable.zip.0*)
if [ ! -e "${parts[0]}" ]; then echo "[失败] 未找到分卷文件 SuperStarWeb-portable.zip.001 ..."; exit 1; fi
cat "${parts[@]}" > _SuperStarWeb-joined.zip
rm -rf SuperStarWeb
mkdir -p SuperStarWeb
if command -v unzip >/dev/null 2>&1; then
  unzip -q -o _SuperStarWeb-joined.zip -d SuperStarWeb
else
  python3 -c "import zipfile; zipfile.ZipFile('_SuperStarWeb-joined.zip').extractall('SuperStarWeb')"
fi
rm -f _SuperStarWeb-joined.zip
echo "[OK] 已解压到 SuperStarWeb/，运行 bash SuperStarWeb/start.sh 即可。"
