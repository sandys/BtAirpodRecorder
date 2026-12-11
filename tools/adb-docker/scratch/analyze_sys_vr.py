import re,sys
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
PID=sys.argv[5] if len(sys.argv)>5 else '13050'
tags=sys.argv[1]
mx=int(sys.argv[2]); w=int(sys.argv[3]); skip=int(sys.argv[4]) if len(sys.argv)>4 else 0
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
tg=re.compile(tags);seen=set();n=0
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or m.group(2)!=PID or not tg.search(m.group(5)) or l in seen: continue
        seen.add(l);n+=1
        if skip<n<=skip+mx: print(l[11:].rstrip()[:w])
print('TOTAL',n)
