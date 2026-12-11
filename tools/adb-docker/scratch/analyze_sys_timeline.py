import re,sys
base='/home/sss/Code/voice-recorder/tools/adb-docker/logs/'
lo,hi=sys.argv[1],sys.argv[2]; W=int(sys.argv[3]) if len(sys.argv)>3 else 210
rx=re.compile(r'^\d{4}-\d\d-\d\d (\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+) (\w) (.*?): (.*)')
sel=[
 (r'^(btm_acl|btif_dm|bt_btif_dm|bt_bta_dm)$', r'NotifyAclLinkDown|btif_dm_acl_evt|bta_dm_acl_(up|down)|acl_up|connected'),
 (r'^(acl|bluetooth)$', r'OnConnectFail|OnConnectSuccess|Connection (complete|failed)|on_connection_complete|acl.*(connected|disconnect)|bta_ag_sco_(open|close|conn|shutdown)|bta_ag_sco_event|bta_ag_sco_codec|bta_ag_(rfc|open)|Disconnect|disconnect'),
 (r'^BluetoothRemoteDevices$', r'aclStateChangeCallback|bond'),
 (r'^(HeadsetStateMachine|A2dpStateMachine|BluetoothActiveDeviceManager|HeadsetService|A2dpService|BluetoothHeadsetServiceJni|HeadsetAudioManager|AvrcpTargetService)$', r'.'),
 (r'^bluetooth-a2dp$', r'btif_report_(connection|audio)_state|bta2dp_(audio|connection)_state_callback|START_STREAM|SUSPEND_STREAM_REQ|OnEnter'),
 (r'^AudioManager$', r'bt_|sco|g_record|g_sco'),
 (r'^AS\.(BtHelper|AudioDeviceInventory|AudioDeviceBroker|AudioService)$', r'onSetBtScoActiveDevice|BT Connection|handleDeviceConnection|updateCommunicationRoute|Dispatch onCommunicationDeviceChanged|setCommunicationDevice|setMode|onUpdateAudioMode|startBluetoothSco|stopBluetoothSco|setBluetoothScoOn|MSG_|mode|SCO|Sco|btSco|hearing|connect|disconnect'),
 (r'^APM_AudioPolicyManager$', r'getInputForAttr\(\) returns|getInputForAttr found|startInput input|stopInput portId|releaseInput portId|setInputDevice\(\)|setDeviceConnectionStateInt\(\) (connecting|disconnecting)|closeInput\(|setPhoneState|setForceUse\(\) usage [0-9], config [1-9]|updateCallAndOutputRouting|setOutputDevices caller (startSource|stopSource|setDeviceConnectionStateInt).*(a2dp|primary_out|deep_buffer|voip)'),
 (r'^AHAL_HFP_QTI$', r'.'),
 (r'^AHAL_Bluetooth_QTI$', r'.'),
 (r'^AudioFlinger$', r'Record|Input|input'),
 (r'^Telecom *$', r'CallAudioRoute|TYPE_BLUETOOTH|BluetoothDeviceManager|Call|call state|CALL_STATE'),
 (r'^(CachedBluetoothDevice|SBluetoothControllerImpl)$', r'onAclStateChanged|ACLConnectionStateChanged|getConnectionSummary'),
]
sel=[(re.compile(a),re.compile(b)) for a,b in sel]
seen=set();out=[]
for s in ['session-20261211-153747','session-20261211-154342']:
    for l in open(base+s+'/logcat_all.txt',errors='replace'):
        m=rx.match(l)
        if not m or not (lo<=m.group(1)[:8]<=hi) or l in seen: continue
        t=m.group(5).strip()
        for a,b in sel:
            if a.search(t) and b.search(m.group(6)):
                seen.add(l);out.append(l[11:].rstrip()[:W]);break
for o in sorted(out,key=lambda x:x[:12]): print(o)
