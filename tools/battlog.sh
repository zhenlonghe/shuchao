#!/system/bin/sh
# 续航采样（在设备上以 root 跑）。启动：python3 tools/battlog.py start
# 不持唤醒锁：sleep 走单调时钟，设备休眠时一起停，不会把它叫醒，所以只有醒着时才有采样。
#   samples.csv        醒着时每 30 秒一行
#   sleeps.csv         每次熄屏的时间和原因（timeout = 等满自动熄屏，power_button = 手动）
#   cycle-*.txt.gz     每次插电时存一份 batterystats（系统自己记的整段放电历史，拔电后会清零）
DIR=/data/local/tmp/battlog
cd $DIR || exit 1
if [ -f pid ] && read old < pid && grep -q battlog.sh /proc/$old/cmdline 2>/dev/null; then echo "already running $old"; exit 0; fi
echo $$ > pid
B=/sys/class/power_supply
[ -f samples.csv ] || echo "epoch,uptime,plugged,cap,uv,ua,temp,screen,wifi,light_cold,light_warm,cpu_busy,cpu_idle,ms408,ms1800,suspends" > samples.csv
[ -f sleeps.csv ] || echo "epoch,reason" > sleeps.csv
rd() { v=; read -r v < "$1"; } 2>/dev/null
pp=0; ps=
while :; do
  now=${EPOCHREALTIME%.*}
  rd $B/ac/online; p=$v; rd $B/usb/online; [ "$v" = 1 ] && p=1
  if [ "$p" = 1 ] && [ "$pp" != 1 ]; then
    dumpsys batterystats | gzip > cycle-$now.tmp && mv cycle-$now.tmp cycle-$now.txt.gz
  fi
  pp=$p
  s=$(getprop debug.tracing.screen_state)          # 2 = 亮
  if [ "$ps" = 2 ] && [ "$s" != 2 ]; then
    r=$(dumpsys power | grep -m1 mLastSleepReason=); echo "$now,${r#*=}" >> sleeps.csv
  fi
  ps=$s
  rd $B/battery/capacity; c=$v; rd $B/battery/voltage_now; u=$v; rd $B/battery/current_now; i=$v; rd $B/battery/temp; t=$v
  rd /sys/class/net/wlan0/operstate; w=$v
  v=$(</proc/aw99703_sec/led_brightness); v=${v%%$'\n'*}; l1=${v##*:}; v=$(</proc/aw99703/led_brightness); v=${v%%$'\n'*}; l2=${v##*:}   # 冷 / 暖，只能整块读，第一行才是当前值（第二行是寄存器旧值）；/sys/class/backlight 下那两个恒为 0
  read -r _ a b k id io q sq _ < /proc/stat; read -r up _ < /proc/uptime
  f0=; f1=
  while read -r f n; do case $f in 408000) f0=$((n*10));; 1800000) f1=$((n*10));; esac; done < /sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state
  rd /sys/power/suspend_stats/success
  echo "$now,$up,$p,$c,$u,$i,$t,$s,$w,$l1,$l2,$((a+b+k+q+sq)),$((id+io)),$f0,$f1,$v" >> samples.csv
  sleep 30
done
