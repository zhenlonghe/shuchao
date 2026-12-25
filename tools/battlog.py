#!/usr/bin/env python3
"""续航采样：start 推脚本并启动（重启设备后要再跑一次）| status 看是否在跑 | stop 停止 | report 拉数据、按放电周期汇总。
用法：python3 tools/battlog.py report [设备地址]"""
import collections, csv, glob, gzip, os, re, subprocess, sys
CMD = sys.argv[1] if len(sys.argv) > 1 else "report"
DEV = sys.argv[2] if len(sys.argv) > 2 else "192.168.50.104:5555"
DIR = "/data/local/tmp/battlog"
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "build", "battlog")

def adb(*a): return subprocess.run(["adb", "-s", DEV, *a], capture_output=True, text=True)
def sec(s): return sum(int(v) * dict(d=86400, h=3600, m=60, s=1, ms=.001)[u] for v, u in re.findall(r"(\d+)(ms|d|h|m|s)", s))
ALIVE = f'p=$(cat {DIR}/pid 2>/dev/null); [ -n "$p" ] && grep -q battlog.sh /proc/$p/cmdline 2>/dev/null'

def cycle(path):
    text = gzip.open(path, "rt", errors="replace").read()
    hist = text.split("Per-PID Stats")[0]
    start = (re.search(r"RESET:TIME: (\S+)", hist) or [0, "?"])[1]
    st = dict(screen=False, wifi=False, plugged=True)
    last = lvl = on = None; b0 = 0
    T, L, sess = collections.Counter(), collections.Counter(), []
    lo = hi = None
    for l in hist.splitlines():
        m = re.match(r"\s+(\+\S+|0) \(\d+\) (\d{3}) ?(.*)", l)
        if not m: continue
        t, b, x = sec(m[1]), int(m[2]), m[3]
        if last is not None and t >= last and not st["plugged"]:
            k = (st["screen"], st["wifi"]); T[k] += t - last; L[k] += lvl - b
            hi = lvl if hi is None else hi; lo = b
        last, lvl = t, b
        for s, k in re.findall(r"(?:^|\s)([+-])(screen|wifi|plugged)(?=\s|$)", x):
            if k == "screen":
                if s == "+": on, b0 = t, b
                elif on is not None:
                    if not st["plugged"]: sess.append(t - on)
                    on = None
            st[k] = s == "+"
    uid = {u: sec(a) + sec(c) for u, a, c in re.findall(r"^  (u0a\d+|\d+):\n(?:    .*\n)*?    Total cpu time: u=(.*?) s=(.*?) *$", text, re.M)}
    f = lambda k: [sec(x) for x in re.search(k + r": (.*?) \([\d.]+%\) realtime, (.*?) \(", text).groups()]
    (r0, u0), (r1, u1) = f("Time on battery"), f("Time on battery screen off")
    awake = (u0 - u1) / (r0 - r1) if r0 > r1 else None      # 亮屏时处理器醒着的比例（低耗电模式会让它停在一页上时休眠）
    return start, hi, lo, T, L, sess, uid, awake

def rate(h, p): return f"{h:6.2f}h {p:3d}% {p / h:6.2f}%/h" if h > .01 else "  —"

def report():
    os.makedirs(OUT, exist_ok=True)
    r = adb("pull", DIR + "/.", OUT)
    print("拉取：" + (r.stdout + r.stderr).strip().splitlines()[-1])
    pk = {f"u0a{int(u) - 10000}": p for p, u in re.findall(r"package:(\S+) uid:(\d+)", adb("shell", "pm list packages -U").stdout) if int(u) >= 10000}
    seen = {}
    for f in sorted(glob.glob(OUT + "/cycle-*.txt.gz")):
        c = cycle(f); seen[c[0]] = c                      # 同一周期留最后一份
    for start, hi, lo, T, L, sess, uid, awake in seen.values():
        if sum(T.values()) < 3600: continue                 # 临时拔一下线的不算
        g = lambda f: (sum(v for k, v in T.items() if f(k)) / 3600, sum(v for k, v in L.items() if f(k)))
        on, off = g(lambda k: k[0]), g(lambda k: not k[0])
        print(f"\n== {start} 起  {hi}% → {lo}%  共 {on[0] + off[0]:.1f}h")
        print("  亮屏          ", rate(*on)); print("  亮屏·Wi-Fi 开 ", rate(*g(lambda k: k == (True, True))))
        print("  亮屏·Wi-Fi 关 ", rate(*g(lambda k: k == (True, False)))); print("  熄屏          ", rate(*off))
        print(f"  亮屏 {len(sess)} 次，平均 {sum(sess) / max(len(sess), 1) / 60:.1f} 分钟")
        if awake is not None: print(f"  亮屏时处理器醒着 {awake:.0%}")
        if on[0] > .5 and on[1]: print(f"  折算满电连续亮屏 {100 * on[0] / on[1]:.1f}h")
        for u, s in sorted(uid.items(), key=lambda x: -x[1])[:6]: print(f"    CPU {s / 60:5.1f} 分  {pk.get(u, 'uid ' + u)}")
    rows = list(csv.reader(open(OUT + "/sleeps.csv")))[1:]
    print(f"\n熄屏原因（采样开始以来 {len(rows)} 次）：", dict(collections.Counter(r[1] for r in rows)))
    s = [r for r in csv.DictReader(open(OUT + "/samples.csv")) if None not in r.values()]
    lit = [r for r in s if r["screen"] == "2" and r["plugged"] == "0"]
    print(f"采样 {len(s)} 行，其中用电池亮屏 {len(lit)} 行；前光开着的占", f"{sum(int(r['light_cold'] or 0) + int(r['light_warm'] or 0) > 0 for r in lit) / len(lit):.0%}" if lit else "—")

if CMD == "start":
    adb("connect", DEV); adb("shell", "mkdir -p " + DIR)
    print(adb("push", os.path.join(HERE, "battlog.sh"), DIR + "/battlog.sh").stdout.strip())
    adb("shell", f"cd {DIR}; setsid nohup sh {DIR}/battlog.sh >> {DIR}/err.log 2>&1 < /dev/null &")
if CMD == "stop": adb("shell", ALIVE + " && kill -9 $p")
if CMD in ("start", "stop", "status"):
    print(adb("shell", ALIVE + f' && echo "在跑 pid=$p" || echo 没在跑; tail -n 2 {DIR}/samples.csv').stdout.strip())
if CMD == "report": report()
