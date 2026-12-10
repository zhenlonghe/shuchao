#!/usr/bin/env python3
"""
生成内置词典：app/src/main/assets/dict/{hanzi,english}.dict

  python3 tools/build_dict.py <src 目录> app/src/main/assets/dict

<src 目录> 里要有三份源数据（都是 MIT 许可，见 assets/dict/NOTICE.txt）：
  word.json         https://github.com/pwxcoo/chinese-xinhua  data/word.json（新华字典，1.6 万字）
  char_detail.json  https://github.com/mapull/chinese-dictionary  character/char_detail.json（2 万字，补前者解析不出的字）
  ecdict.csv        https://github.com/skywind3000/ECDICT  ecdict.csv（英汉，77 万条，只留常用的 ~6 万）

文件格式（DictFile.kt 读）：
  "SCD1" | u32 条数 n | u32 偏移 × (n+1) | 记录区
  记录 = 词头 UTF-8 + '\\0' + 释义 UTF-8，按词头的 UTF-8 字节序排好（= 码点序），二分查找。
释义是几行文字：
  "#xxx"  读音（汉字 = 拼音，英文 = 音标）；后面的行是这个读音下的义项
  "=xxx"  另见词条 xxx（英文：变形 → 原形；汉字：繁体 → 简体）；只有这一行 = 纯跳转
  其余     一行一个义项
"""
import csv
import json
import re
import struct
import sys
from pathlib import Path

PY = "a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüɑńňǹḿɡê"
BLOCK_SPLIT = re.compile(r"\n\s*\n")
# 一个读音一块：「字（繁）pinyin 后面可能直接跟义项」
HEAD = re.compile(r"^(?P<c>\S)(?:（[^）]*）)?\s*(?P<py>·?[%s]+)\s*(?P<rest>.*)$" % PY, re.S)
NUM = re.compile(r"[⒈⒉⒊⒋⒌⒍⒎⒏⒐⒑⒒⒓⒔⒕⒖⒗⒘⒙⒚⒛①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳]|(?<![0-9.])\d{1,2}\.(?!\d)")
SEE_ALSO = re.compile(r"(又见|另见)[^。]*。?$")


def plain(line):
    """义项行不能以 # / = 开头（那是格式标记），换成全角。"""
    return {"#": "＃", "=": "＝"}.get(line[:1], line[:1]) + line[1:]


def translation(r):
    return [plain(t.strip()) for t in r["translation"].replace("\\n", "\n").split("\n") if t.strip()]


def senses(text):
    out = []
    for s in NUM.split(text.replace("\n", "")):
        s = SEE_ALSO.sub("", s.strip()).strip()
        if s and not re.fullmatch(r"[\W_～]*", s):
            out.append(plain(s))
    return out


def xinhua_basic(x):
    """新华字典 word.json 的 explanation 前半是《汉语大字典》式的详细解释（古文引文多），后半是基本解释——只要后半。"""
    c = x["word"]
    blocks = [b.strip() for b in BLOCK_SPLIT.split(x["explanation"])]
    heads = []   # [拼音, [块文字]]
    cur = None
    for i, b in enumerate(blocks):
        m = HEAD.match(b)
        # 第一块是详细解释的抬头（「着  zhao」），后面没跟义项就不算
        if m and m["c"] == c and (i > 0 or m["rest"].strip()):
            cur = [m["py"], [m["rest"]]]
            heads.append(cur)
            continue
        if b.startswith("【"):   # 词语，不要
            cur = None
            continue
        if cur is not None:
            cur[1].append(b)
    out = [(py, senses("\n".join(parts))) for py, parts in heads]
    out = [(py, s) for py, s in out if s]
    if out:
        return out
    # 没有读音抬头、直接从「⒈」开始的（如「安」）：读音用 pinyin 字段
    for i, b in enumerate(blocks):
        if b.startswith("⒈"):
            rest = []
            for b2 in blocks[i:]:
                if b2.startswith("【"):
                    break
                rest.append(b2)
            s = senses("\n".join(rest))
            if s:
                return [(x["pinyin"].replace("ɡ", "g"), s)]
            break
    return []


def mapull(x):
    out = []
    for p in x.get("pronunciations", []):
        s = []
        for e in p.get("explanations", []):
            t = (e.get("content") or "").strip()
            # 字源说明「(会意。…)」、「同本义。」「又。」这类只指向古文引文的，不要
            if not t or t.startswith("(") or t in ("同本义。", "又。", "同本义") or re.fullmatch(r"[\W_]*", t):
                continue
            if e.get("same"):
                t += f"同「{e['same']}」。"
            s.append(plain(t.lstrip(",，")))
        if s:
            out.append((p["pinyin"], s))
    return out


def load_concat_json(path):
    """mapull 的文件是一个个对象首尾相接，不是一个数组。"""
    dec = json.JSONDecoder()
    s = Path(path).read_text(encoding="utf-8")
    i, out = 0, []
    while i < len(s):
        while i < len(s) and s[i] in " \n\r\t,[]":
            i += 1
        if i >= len(s):
            break
        o, i = dec.raw_decode(s, i)
        out.append(o)
    return out


def build_hanzi(src):
    entries = {}
    xinhua = json.loads((src / "word.json").read_text(encoding="utf-8"))
    for x in xinhua:
        b = xinhua_basic(x)
        if b and x["word"] not in entries:
            entries[x["word"]] = b
    fallback = 0
    for x in load_concat_json(src / "char_detail.json"):
        c = x.get("char")
        if c and c not in entries:
            b = mapull(x)
            if b:
                entries[c] = b
                fallback += 1
    out = {c: "\n".join(f"#{py}\n" + "\n".join(s) for py, s in b) for c, b in entries.items()}
    # 繁体 → 简体
    alias = 0
    for x in xinhua:
        old = x.get("oldword", "")
        if len(old) == 1 and old != x["word"] and old not in out and x["word"] in out:
            out[old] = "=" + x["word"]
            alias += 1
    print(f"汉字：新华 {len(entries) - fallback}，补 {fallback}，繁体跳转 {alias}", file=sys.stderr)
    return out


def build_english(src):
    csv.field_size_limit(1 << 30)
    rows = {}
    with open(src / "ecdict.csv", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            rows[r["word"]] = r

    def common(r):
        if not r["translation"].strip():
            return False
        frq, bnc = int(r["frq"] or 0), int(r["bnc"] or 0)
        return bool(r["tag"].strip()) or r["collins"] not in ("", "0") or r["oxford"] == "1" or 0 < frq <= 50000 or 0 < bnc <= 50000

    def lemma(r):
        for part in r["exchange"].split("/"):
            if part.startswith("0:"):
                return part[2:]
        return None

    out = {}
    keep = [r for r in rows.values() if re.fullmatch(r"[A-Za-z][A-Za-z'\-]*", r["word"]) and common(r)]
    for r in keep:
        lines = []
        ph = r["phonetic"].strip()
        if ph:
            lines.append("#" + ph)
        lines += translation(r)
        base = lemma(r)
        if base and base != r["word"] and base in rows:
            lines.append("=" + base)
        out[r["word"]] = "\n".join(lines)
    # 原形的各种变形（went → go）：变形自己不在表里的，做成跳转
    alias = 0
    for r in keep:
        for part in r["exchange"].split("/"):
            k, _, form = part.partition(":")
            if k in ("p", "d", "i", "3", "r", "t", "s") and form and form not in out and re.fullmatch(r"[A-Za-z][A-Za-z'\-]*", form):
                out[form] = "=" + r["word"]
                alias += 1
    # 跳转目标要在表里（原形可能被常用度筛掉了）——不在就补进来
    for v in list(out.values()):
        for line in v.split("\n"):
            if line.startswith("=") and line[1:] not in out:
                r = rows[line[1:]]
                ph = r["phonetic"].strip()
                out[r["word"]] = "\n".join(([f"#{ph}"] if ph else []) + translation(r))
    print(f"英文：{len(keep)} 词，变形跳转 {alias}，共 {len(out)}", file=sys.stderr)
    return out


def write(entries, path):
    items = sorted((k.encode("utf-8"), v.encode("utf-8")) for k, v in entries.items())
    body = bytearray()
    offsets = []
    for k, v in items:
        offsets.append(len(body))
        body += k + b"\0" + v
    offsets.append(len(body))
    with open(path, "wb") as f:
        f.write(b"SCD1" + struct.pack(">I", len(items)) + struct.pack(f">{len(offsets)}I", *offsets) + body)
    print(f"{path}: {len(items)} 条，{Path(path).stat().st_size / 1e6:.1f} MB", file=sys.stderr)


def main():
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    dst.mkdir(parents=True, exist_ok=True)
    write(build_hanzi(src), dst / "hanzi.dict")
    write(build_english(src), dst / "english.dict")


if __name__ == "__main__":
    main()
