import re,glob,os
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
for s in ['session-20261211-153747','session-20261211-154342']:
    prev=None
    for f in sorted(glob.glob(base+s+'/snap/*_recs.txt')):
        L=open(f,errors='replace').read().split('\n')
        out=[]
        cur=None
        for i,l in enumerate(L):
            if l.startswith('Historical Thread Log'): break
            if l.startswith('Input thread'):
                cur=re.search(r'name (\w+)',l).group(1);io=None
            elif l.startswith('Output thread') or l.startswith('Duplicating') : cur=None
            if cur:
                if 'I/O handle' in l: io=l.split(':')[1].strip()
                if l.startswith('  Input device'): dev=l.split('(')[-1].rstrip(')')
                if l.strip().startswith('yes ') or re.match(r'\s+(yes|no)\s+\d+\s+\d+/',l):
                    out.append((cur,io,dev,' '.join(l.split())[:90]))
        key=str(out)
        n=os.path.basename(f)[:11]
        if key!=prev: print(s[-6:],n,out if out else 'no active input tracks'); prev=key
