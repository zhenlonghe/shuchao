#!/usr/bin/env python3
"""
生成内置词典：app/src/main/assets/dict/{chinese,english}.dict

  python3 tools/build_dict.py <src 目录> app/src/main/assets/dict

<src 目录> 里要有这些源数据（许可见 assets/dict/NOTICE.txt）：
  word.json           https://github.com/pwxcoo/chinese-xinhua  data/word.json（新华字典，1.6 万字）
  char_detail.json    https://github.com/mapull/chinese-dictionary  character/char_detail.json（2 万字，补前者解析不出的字）
  mapull_word.json    同上  word/word.json（词语 + 成语，30 万条）
  revised.json        https://github.com/g0v/moedict-data  dict-revised.json.xz 解开（教育部《重編國語辭典修訂本》，16 万条）
  TSCharacters.txt、TSPhrases.txt   https://github.com/BYVoid/OpenCC  data/dictionary/（繁 → 简，只用来给上一本的词头建简体索引）
  ecdict.csv          https://github.com/skywind3000/ECDICT  ecdict.csv（英汉，77 万条）
  oewn/               https://github.com/globalwordnet/english-wordnet  english-wordnet-2026-json.zip 解开（英英释义 + 例句）

文件格式（dict/Dictionary.kt 的 DictFile 读；APK 里不再压缩，直接 mmap）：
  "SCD2" | u32 块数 n | u32 块偏移 × (n+1) | u32 首词偏移 × (n+1) | 各块第一个词头（UTF-8 连着放） | 各块（zlib）
  偏移都从文件头算。一块解开 ≈ 64KB，是一串「词头 UTF-8 \\0 释义 UTF-8 \\0」；全部记录按词头的 UTF-8 字节序排好（= 码点序）。
释义是几行文字：
  "#xxx"  读音（汉字 = 拼音，英文 = 音标）；后面的行是这个读音下的义项
  "=xxx"  另见词条 xxx（英文：变形 → 原形；汉字：繁体 → 简体）；只有这一行 = 纯跳转
  "+xxx"  上一个义项的例句 / 书证，或整条的出处、近义词
  "@xxx"  下面的内容出自另一本词典 xxx
  其余     一行一个义项
"""
import csv
import json
import re
import struct
import sys
import zlib
from pathlib import Path

PY = "a-zA-Zāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüɑńňǹḿɡê"
BLOCK_SPLIT = re.compile(r"\n\s*\n")
# 一个读音一块：「字（繁）pinyin 后面可能直接跟义项」
HEAD = re.compile(r"^(?P<c>\S)(?:（[^）]*）)?\s*(?P<py>·?[%s]+)\s*(?P<rest>.*)$" % PY, re.S)
NUM = re.compile(r"[⒈⒉⒊⒋⒌⒍⒎⒏⒐⒑⒒⒓⒔⒕⒖⒗⒘⒙⒚⒛①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳]|(?<![0-9.])\d{1,2}\.(?!\d)")
SEE_ALSO = re.compile(r"(又见|另见)[^。]*。?$")


def plain(line):
    """义项行不能以 # / = / + / @ 开头（那是格式标记），换成全角。"""
    return {"#": "＃", "=": "＝", "+": "＋", "@": "＠"}.get(line[:1], line[:1]) + line[1:]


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



# ---- 词语 ------------------------------------------------------------------------------------------

MOE = "@教育部《重編國語辭典修訂本》"
HAN = re.compile(r"[\u3007\u3400-\u9fff\U00020000-\U0003ffff]")


def han_only(w):
    """词头只留汉字：成语里的逗号（「既来之，则安之」）去掉，查的时候也这么归一。"""
    return "".join(HAN.findall(w))


def simplifier(src):
    chars, phrases = {}, {}
    for name, table in (("TSCharacters.txt", chars), ("TSPhrases.txt", phrases)):
        for line in (src / name).read_text(encoding="utf-8").splitlines():
            k, _, v = line.partition("\t")
            if v and not k.startswith("#"):
                table[k] = v.split()[0]
    longest = max(map(len, phrases))

    def convert(w):
        out, i = "", 0
        while i < len(w):
            for n in range(min(longest, len(w) - i), 1, -1):
                if w[i:i + n] in phrases:
                    out += phrases[w[i:i + n]]
                    i += n
                    break
            else:
                out += chars.get(w[i], w[i])
                i += 1
        return out
    return convert


def moe_entry(x):
    """教育部的条目原样照录（CC BY-ND：可以换格式，不能改文字），只去掉注音。"""
    lines = [MOE]
    for h in x["heteronyms"]:
        body = []
        for d in h.get("definitions", []):
            if not d.get("def", "").strip():
                continue
            kind = d.get("type", "")
            body.append((f"〔{kind}〕" if kind else "") + plain(d["def"].strip()))
            for k in ("example", "quote", "link"):
                body += ["+" + t.strip() for t in d.get(k, []) if t.strip()]
            for k, label in (("synonyms", "相似"), ("antonyms", "相反")):
                if d.get(k):
                    body.append(f"+{label}：" + d[k].replace(",", "、"))
        if body:
            lines += ["#" + h.get("pinyin", "").strip()] + body
    return "\n".join(line.replace("\n", "") for line in lines) if len(lines) > 1 else None


def corrupted(text):
    """源数据残缺到读不通：乱码、引号只剩一半。"""
    return bool(re.search(r"[§◇]|c0\d\d", text)) or text.count("“") != text.count("”")


def glued(word, text):
    """例句和释义粘在一起（丢了冒号）：「徘徊不进踌躇不前」。还读得懂。"""
    return any(m.start() > 0 and HAN.match(text[m.start() - 1]) for m in re.finditer(re.escape(word), text))


def word_entry(x):
    text = x["explanation"].replace("﹐", "，").replace("﹑", "、").replace("﹔", "；").replace("．", "·")
    lines = ["#" + x["pinyin"]]
    lines += [plain(t.strip()) for t in re.split(r"；\s+", text.replace("\n", " ")) if t.strip()]

    def cited(q):
        return "《{}》".format(q["book"]) if q.get("book") and "《" not in q["book"] else q.get("book") or ""
    for key, label in (("source", "出处"), ("quote", "例"), ("example", "例")):
        q = x.get(key)
        if isinstance(q, str):
            q = {"text": q}
        if q and q.get("text"):
            lines.append("+{}：{}{}".format(label, q["text"].strip().replace("\n", ""), f"（{cited(q)}）" if cited(q) else ""))
    for key, label in (("similar", "近义"), ("opposite", "反义")):
        if x.get(key):
            lines.append(f"+{label}：" + "、".join(x[key][:6] if isinstance(x[key], list) else [x[key]]))
    return "\n".join(lines)


def add_words(src, out):
    """词语：简明的那本为主；它没有的、残缺的用教育部辞典，例句粘连的两本都列（简明的在前：教育部的常把古义和引文放前面）。单字也用教育部的补缺。"""
    to_simplified = simplifier(src)
    moe = {}
    for x in json.loads((src / "revised.json").read_text(encoding="utf-8")):
        k, e = han_only(to_simplified(x["title"])), moe_entry(x)
        # 有的词头含造字编码（{[8e41]}），去掉后不是原来的词了
        if e and k and "{" not in x["title"]:
            moe[k] = moe[k] + "\n" + e.split("\n", 1)[1] if k in moe else e
    n = replaced = both = 0
    for x in load_concat_json(src / "mapull_word.json"):
        k, text = han_only(x["word"]), x.get("explanation")
        if len(k) < 2 or not text or k in out:
            continue
        if k in moe and corrupted(text):
            replaced += 1
            continue
        out[k] = word_entry(x)
        if k in moe and glued(x["word"], text):
            out[k] += "\n" + moe[k]
            both += 1
        n += 1
    filled = 0
    for k, e in moe.items():
        if k not in out:
            out[k] = e
            filled += 1
    print(f"词语：简明 {n}，教育部 {filled}（其中替换残缺的 {replaced}），两本都列 {both}", file=sys.stderr)
    return out


# ---- 英文 ------------------------------------------------------------------------------------------

POS = {"n": "n.", "v": "v.", "a": "adj.", "s": "adj.", "r": "adv."}
WORD = re.compile(r"[A-Za-z][A-Za-z'\-]*")
PHRASE = re.compile(r"[A-Za-z][A-Za-z'\-]*(?: [A-Za-z][A-Za-z'\-]*){1,4}")
BE = {"am": "be", "is": "be", "are": "be", "was": "be", "were": "be", "been": "be"}
CONTRACTIONS = {
    "'ll": "= will / shall", "'d": "= had / would", "'ve": "= have", "'re": "= are", "'m": "= am",
}
NEGATIVES = {
    "can't": "can", "won't": "will", "shan't": "shall", "mustn't": "must", "needn't": "need", "mightn't": "might", "oughtn't": "ought",
    "couldn't": "could", "wouldn't": "would", "shouldn't": "should", "don't": "do", "doesn't": "does", "didn't": "did",
    "isn't": "is", "aren't": "are", "wasn't": "was", "weren't": "were", "hasn't": "has", "haven't": "have", "hadn't": "had",
}


def phonetic(p):
    """ECDICT 的音标是老式写法、用了形近的西里尔字母，换成 IPA 的字符。"""
    return p.strip().replace("ә", "ə").replace("'", "ˈ").replace(",", "ˌ").replace(":", "ː")


def load_wordnet(src):
    """词 → [(词性, 释义, 例句)]，每个词性最多 6 条（WordNet 按常用度排）；另返回不规则变形和音标。"""
    files = sorted((src / "oewn").rglob("*.json"))
    synsets = {}
    for f in files:
        if not f.name.startswith(("entries-", "frames")):
            synsets.update(json.loads(f.read_text(encoding="utf-8")))
    senses, forms, prons = {}, {}, {}
    for f in files:
        if not f.name.startswith("entries-"):
            continue
        for word, by_pos in json.loads(f.read_text(encoding="utf-8")).items():
            for pos, e in by_pos.items():
                for s in e.get("sense", [])[:6]:
                    syn = synsets[s["synset"]]
                    examples = [x if isinstance(x, str) else x.get("text", "") for x in syn.get("example", [])]
                    # 例句优先挑真用到这个词的（同一组同义词共用例句）
                    own = [x for x in examples if word.lower()[:4] in x.lower()]
                    senses.setdefault(word, []).append((POS[pos[0]], syn["definition"][0], own[0] if own else ""))
                for form in e.get("form", []):
                    forms.setdefault(form, word)
                for p in e.get("pronunciation", [])[:1]:
                    prons.setdefault(word, p["value"])
    return senses, forms, prons


def build_english(src):
    csv.field_size_limit(1 << 30)
    with open(src / "ecdict.csv", encoding="utf-8") as f:
        rows = {r["word"].strip(): r for r in csv.DictReader(f) if r["translation"].strip()}
    wordnet, forms, prons = load_wordnet(src)

    def common(r):
        frq, bnc = int(r["frq"] or 0), int(r["bnc"] or 0)
        return bool(r["tag"].strip()) or r["collins"] not in ("", "0") or r["oxford"] == "1" or 0 < frq <= 50000 or 0 < bnc <= 50000

    commons = {w.lower() for w, r in rows.items() if common(r)}

    def useful(w, r):
        """单词全收，只去掉光有机器抓来的「[网络]」释义的；短语只收常用词组成的、不全是专业术语的。"""
        lines = [t for t in translation(r) if not t.startswith("[网络]")]
        if WORD.fullmatch(w):
            return bool(lines) or w in wordnet
        return bool(PHRASE.fullmatch(w)) and any(not t.startswith("[") for t in lines) and all(p.lower() in commons for p in w.split(" "))

    def lemma(r):
        for part in r["exchange"].split("/"):
            if part.startswith("0:"):
                return part[2:]
        return None

    out = {}
    keep = {w: r for w, r in rows.items() if useful(w, r)}
    singles = sum(" " not in w for w in keep)
    extra = [w for w in wordnet if w not in keep and (WORD.fullmatch(w) or PHRASE.fullmatch(w))]
    for w in [*keep, *extra]:
        r = keep.get(w)
        lines = []
        ph = phonetic(r["phonetic"]) if r else ""
        if ph or w in prons:
            lines.append("#" + (ph or prons[w]))
        if r:
            t = translation(r)
            lines += [x for x in t if not x.startswith("[网络]")] or (t if w not in wordnet else [])   # 机器抓来的「[网络]」释义没别的可用时才留
        if w in wordnet:
            lines.append("@Open English WordNet")
            for pos, definition, example in wordnet[w]:
                lines.append(f"{pos} {definition}")
                if example:
                    lines.append("+" + example)
        base = lemma(r) if r else None
        if base and base != w and base in keep:
            lines.append("=" + base)
        out[w] = "\n".join(line.replace("\n", " ") for line in lines)
    # 变形自己不在表里的（went → go），做成跳转
    alias = 0
    for w, r in keep.items():
        for part in r["exchange"].split("/"):
            k, _, form = part.partition(":")
            if k in ("p", "d", "i", "3", "r", "t", "s") and form not in out and WORD.fullmatch(form):
                out[form] = "=" + w
                alias += 1
    for form, w in {**forms, **BE}.items():
        if w not in out or form == w or not WORD.fullmatch(form):
            continue
        if form not in out:
            out[form] = "=" + w
            alias += 1
        elif "\n=" not in out[form] and not out[form].startswith("="):
            out[form] += "\n=" + w   # 有自己的释义（am = 上午、left = 左边），原形也要看得到
    # 缩写
    for w, base in NEGATIVES.items():
        out.setdefault(w, f"＝ {base} not\n={base}")
    for pronoun in ("I", "you", "he", "she", "it", "we", "they", "that", "there", "who", "what"):
        for suffix, meaning in CONTRACTIONS.items():
            if (suffix == "'m") == (pronoun == "I") or suffix in ("'ll", "'d", "'ve"):
                out.setdefault(pronoun + suffix, "＝ " + pronoun + meaning[1:])
    print(f"英文：单词 {singles}，短语 {len(keep) - singles}，WordNet 补 {len(extra)}，变形跳转 {alias}，共 {len(out)}", file=sys.stderr)
    return out


BLOCK = 64 * 1024


def write(entries, path):
    items = sorted((k.encode("utf-8"), v.encode("utf-8")) for k, v in entries.items())
    firsts, blocks, cur = [], [], bytearray()
    for k, v in items:
        assert b"\0" not in k + v
        if not cur:
            firsts.append(k)
        cur += k + b"\0" + v + b"\0"
        if len(cur) >= BLOCK:
            blocks.append(zlib.compress(bytes(cur), 9))
            cur = bytearray()
    if cur:
        blocks.append(zlib.compress(bytes(cur), 9))

    def offsets(parts, at):
        out = [at]
        for p in parts:
            out.append(out[-1] + len(p))
        return out
    n = len(blocks)
    key_offsets = offsets(firsts, 8 + 8 * (n + 1))
    block_offsets = offsets(blocks, key_offsets[-1])
    with open(path, "wb") as f:
        f.write(b"SCD2" + struct.pack(">I", n) + struct.pack(f">{n + 1}I", *block_offsets) + struct.pack(f">{n + 1}I", *key_offsets))
        f.write(b"".join(firsts) + b"".join(blocks))
    print(f"{path}: {len(items)} 条，{n} 块，{Path(path).stat().st_size / 1e6:.1f} MB", file=sys.stderr)


def main():
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    dst.mkdir(parents=True, exist_ok=True)
    write(add_words(src, build_hanzi(src)), dst / "chinese.dict")
    write(build_english(src), dst / "english.dict")


if __name__ == "__main__":
    main()
