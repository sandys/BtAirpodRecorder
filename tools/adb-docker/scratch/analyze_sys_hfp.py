import re
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
h=[];t=[];seen=set();other=set()
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or l in seen: continue
        tag=m.group(5).strip()
        if tag=='AHAL_HFP_QTI':
            seen.add(l)
            if 'enter' in m.group(6): h.append(m.group(1))
            else: other.add(m.group(6)[:60])
        elif tag=='AHAL_SecModulePrimary' and 'temperature' in m.group(6): seen.add(l);t.append(m.group(1))
def sec(x): hh,mm,ss=x.split(':'); return int(hh)*3600+int(mm)*60+float(ss)
hs=[sec(x) for x in h]; ts=[sec(x) for x in t]
import bisect
near=0
for x in hs:
    i=bisect.bisect(ts,x)
    d=min([abs(ts[j]-x) for j in (i-1,i) if 0<=j<len(ts)] or [99])
    if d<0.05: near+=1
print('hfp enter',len(h),h[0],h[-1],'within50ms of temp poll',near,'other msgs',other)
print('sample gaps',[round(hs[i+1]-hs[i],1) for i in range(0,12)])
