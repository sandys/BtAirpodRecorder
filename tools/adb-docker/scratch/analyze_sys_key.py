import re,sys
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
lo,hi=sys.argv[1],sys.argv[2]; W=int(sys.argv[3])
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
P=[
 ('BluetoothRemoteDevices','aclStateChangeCallback'),
 ('BluetoothActiveDeviceManager',r'connection state changed|Active Device Changed|\[API call\]'),
 ('A2dpStateMachine',r'started playing|stopped playing'),
 ('BluetoothHeadsetServiceJni',r'AudioStateCallback|connectAudioNative|disconnectAudioNative'),
 ('HeadsetStateMachine',r'broadcastAudioState|setAudioParameters'),
 ('HeadsetService',r'startVoiceRecognition|stopVoiceRecognition|connectAudio|disconnectAudio|setActiveDevice: device'),
 ('bluetooth',r'bta_ag_sco_event: device.*(CONN_OPEN_E|CONN_CLOSE_E|CLOSE_E|OPEN_E)|btm_sco|SCO.*(connect|disconnect)'),
 ('AS.BtHelper',r'onSetBtScoActiveDevice|BT Connection'),
 ('AS.AudioDeviceInventory',r'handleDeviceConnection\(|made unavailable|now available'),
 ('AS.AudioDeviceBroker',r'Dispatch onCommunicationDeviceChanged|setCommunicationRouteForClient|setBluetoothScoOn|startBluetoothSco|stopBluetoothSco|setMode'),
 ('AS.AudioService',r'setMode|onUpdateAudioMode|mode'),
 ('AudioManager',r'bt_headset_name|bt_wbs|g_record_sec|setMode|bt_sco'),
 ('APM_AudioPolicyManager',r'getInputForAttr\(\) returns|startInput input:|stopInput portId|setInputDevice\(\)|setDeviceConnectionStateInt\(\) (connecting|disconnecting)|setPhoneState|SCO|startSource.*sco|input device'),
 ('AHAL_Bluetooth_QTI',r'setScoConfig'),
 ('AudioRecord',r'.'),
]
P=[(re.compile('^'+a+'$'),re.compile(b)) for a,b in P]
seen=set();out=[]
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or not (lo<=m.group(1)[:8]<=hi) or l in seen: continue
        t=m.group(5).strip()
        for a,b in P:
            if a.match(t) and b.search(m.group(6)):
                seen.add(l); x=l[11:].rstrip()
                x=re.sub(r'AudioDeviceAttributes: role:output ','ADA ',x)
                out.append(x[:W]);break
for o in sorted(out,key=lambda x:x[:12]): print(o)
