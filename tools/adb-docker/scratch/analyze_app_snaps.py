import re,glob,os
B='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
rows=[]
for s in ['session-20261211-153747','session-20261211-154342']:
    for a in sorted(glob.glob(B+s+'/snap/*_audio.txt')):
        t=os.path.basename(a).split('_')[1]
        if not('154240'<=t<='154520'): continue
        txt=open(a,errors='replace').read()
        m=re.search(r'## RecordActivityMonitor\n(.*?)\n\n',txt,re.S)
        rec=m.group(1).replace('\n',' | ')[:260] if m else '-'
        pc=re.search(r'Applied Preferred communication device: .*?type:(\w+)',txt)
        ac=re.search(r'Active communication device: .*?type:(\w+)',txt)
        sc=re.search(r'mScoAudioState: (\w+)',txt)
        sn=re.search(r'Bluetooth SCO on, requested: (\w+), applied: (\w+)',txt)
        md=re.search(r'Actual mode = (\w+)',txt)
        r=a.replace('_audio','_recs')
        inp='-'
        if os.path.exists(r):
            rt=open(r,errors='replace').read()
            ins=re.findall(r'Input thread .*?name (\w+).*?Standby: (\w+).*?Input device: (\S+ \(\w+\)).*?Audio source: (\d+ \(\w+\)).*?Frames read: (\d+)',rt,re.S)
            inp=' ;; '.join(f'{n} stby={sb} {d} src={so} fr={f}' for n,sb,d,so,f in ins if sb=='no' or True)
        rows.append((t,rec,pc and pc.group(1),ac and ac.group(1),sc and sc.group(1),sn and sn.groups(),md and md.group(1),inp))
for r in rows:
    print(r[0],'|',r[2],r[3],r[4],r[5],r[6]); print('   REC:',r[1]); print('   IN :',r[7][:330])
