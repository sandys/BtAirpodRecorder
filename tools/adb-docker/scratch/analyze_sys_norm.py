import re,sys,collections
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
tag=sys.argv[1]; lo,hi=sys.argv[2],sys.argv[3]; top=int(sys.argv[4])
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
c=collections.Counter();ex={};f={}
seen=set()
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or not re.fullmatch(tag,m.group(5).strip()) or not (lo<=m.group(1)[:8]<=hi) or l in seen: continue
        seen.add(l)
        k=re.sub(r'0x[0-9a-f]+|\d+','#',m.group(6))[:90]
        c[k]+=1;ex.setdefault(k,l[11:200].rstrip())
for k,v in c.most_common(top): print(v,ex[k])
