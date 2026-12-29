#!/usr/bin/env python3
"""把真机 dump 出来的 profile 整理成 app/src/main/baseline-prof.txt。采集步骤见 CLAUDE.md「Baseline profile」。

用法：python3 tools/make_baseline_prof.py <dev.zhenlong.reader-primary.prof.txt>
"""
import re
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "app/src/main/baseline-prof.txt"
HEADER = """\
# Baseline profile：真机（墨案 Pantone6）用 benchmark 构建采集，由 tools/make_baseline_prof.py 生成，步骤见 CLAUDE.md「Baseline profile」。
# 覆盖：冷启动到书架、书架翻屏 / 长按菜单 / 搜索 / 设置 / 统计、文字书开书 + 翻页 + 工具条 + 目录 / 划线 + 查词 / 脚注小窗、漫画进套 + 开卷 + 翻页 + 续下一卷。
# 改动大了（新页面、换引擎）就重采一次；手改没意义。
"""

rules: dict[str, set[str]] = {}
for line in Path(sys.argv[1]).read_text().splitlines():
    if not line or line[0] in "#[":  # 数组描述符行 profgen 不认
        continue
    line = line.split("+]")[0]  # 热点方法行尾的内联缓存，profgen 也不认
    flags, name = re.fullmatch(r"([HSP]*)(L.*)", line).groups()
    rules.setdefault(name, set()).update(flags)

for name, flags in rules.items():
    # speed-profile 只编译标了 H 的方法；小窗、面板采集时只跑过一两次，标的是 P，等于没采。自家方法一共才两千多个，全标热
    if name.startswith("Ldev/zhenlong/") and "->" in name:
        flags.update("HSP")

lines = sorted("".join(f for f in "HSP" if f in flags) + name for name, flags in rules.items())
OUT.write_text(HEADER + "\n".join(lines) + "\n")
print(f"{len(lines)} 条，其中自家方法 {sum(l.startswith('HSPLdev/zhenlong/') for l in lines)}")
