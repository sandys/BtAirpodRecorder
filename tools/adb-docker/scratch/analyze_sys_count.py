import re,sys,collections
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
pats=[re.compile(p,re.I) for p in sys.argv[3:]]
lo,hi=sys.argv[1],sys.argv[2]
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
seen=set();c=collections.Counter();ex={}
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or not (lo<=m.group(1)[:8]<=hi) or l in seen: continue
        seen.add(l)
        for p in pats:
            if p.search(l):
                k=(p.pattern,m.group(2),m.group(5).strip());c[k]+=1;ex.setdefault(k,l[11:230].rstrip())
for k,v in sorted(c.items(),key=lambda x:-x[1])[:40]: print(v,ex[k])
