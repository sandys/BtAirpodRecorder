import re,sys
B='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
TAGS=r' (VR#Recorder|VR#Engine|VR#RecorderHelper|VR#AudioDeviceReceiver|VR#BluetoothHelper|MediaRecorderJNI|VR#EngineOperationHelper|BluetoothHeadset|VR#Event|VR#RecorderSetting|VR#.*Audio[A-Za-z]*|VR#VoiceNoteService)[: ]'
SKIP=r'updateCurrentPlayingList|getDuration|isSaveEnable|OverwriteByDrag|getEngineState|setCategoryID|onEngineUpdate - status : 1011|isStartRealTimeStt|getContentItemCount|clearContentItem'
seen=set();out=[]
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(B+s+'/logcat_all.txt',errors='replace'):
        if not re.search(TAGS,l) or re.search(SKIP,l): continue
        p=l.split()
        if len(p)<6 or not p[2].isdigit(): continue
        if p[2] in ('21448',): continue
        k=l[:200]
        if k in seen: continue
        seen.add(k); out.append(l.rstrip()[:220])
out.sort(key=lambda x:x[:23])
open('/tmp/x/vn_all.txt','w').write('\n'.join(out))
print(len(out))
