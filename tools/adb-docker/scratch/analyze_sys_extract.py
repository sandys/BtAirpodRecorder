import re,sys
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
pat=re.compile(sys.argv[1],re.I)
lo,hi=sys.argv[2],sys.argv[3]
mx=int(sys.argv[4]) if len(sys.argv)>4 else 80
seen=set();n=0
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)')
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or not (lo<=m.group(1)[:8]<=hi): continue
        if pat.search(l) and l not in seen:
            seen.add(l);n+=1
            if n<=mx: print(l[5:].rstrip()[:int(sys.argv[5]) if len(sys.argv)>5 else 260])
print('TOTAL',n)
