import re,sys,collections
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
c=collections.Counter()
rx=re.compile(r'^(\d{4}-\d\d-\d\d) (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): ')
for s in ['session-20261211-153747','session-20261211-154342']:
    first=last=None
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m: continue
        t=m.group(2)
        if first is None: first=m.group(1)+' '+t
        last=m.group(1)+' '+t
        if '15:30'<=t[:5]<='15:46': c[m.group(6).strip()]+=1
    print(s,first,last)
for k,v in c.most_common(int(sys.argv[1]) if len(sys.argv)>1 else 120): print(v,k)
