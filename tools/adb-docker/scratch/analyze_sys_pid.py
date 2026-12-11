import re,sys,collections
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
pid=sys.argv[1]
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
c=collections.Counter();first={};last={}
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or m.group(2)!=pid: continue
        t=m.group(1);k=m.group(5).strip()
        c[k]+=1;first.setdefault(k,t);last[k]=t
for k,v in c.most_common(60): print(v,k,first[k][:8],last[k][:8])
