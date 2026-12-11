import re
B='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
seen=set()
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(B+s+'/logcat_all.txt',errors='replace'):
        if ('setAudioParameters for' in l or 'bta_ag_sco_open: disabled_codecs' in l or 'enableSwbNative' in l or 'btm_send_connect_request: enhanced' in l or 'get_priority_sco_codec' in l or 'BLE_HEADSET' in l or 'IN_BLE' in l) and '15:3' <= l[11:15] or False:
            k=l[:23]+l[40:120]
            if k in seen: continue
            seen.add(k)
            if l[11:19]>='15:35:30': print(l[11:].rstrip()[:260])
