from PIL import Image
import subprocess, re, time, base64, sys
P='io.github.andrewhnn.agent'
def sh(c): return subprocess.run(['adb','shell',c],capture_output=True,text=True).stdout
def tree():
    for _ in range(4):
        sh('uiautomator dump /sdcard/u.xml'); t=sh('cat /sdcard/u.xml')
        if '<node' in t: return t
        time.sleep(2)
    return ''
def find(w,t):
    for n in re.findall(r'<node [^>]*>',t):
        if f'text="{w}"' in n or f'content-desc="{w}"' in n:
            a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()); return (a+c)//2,(b+d)//2
def tap(w):
    p=find(w,tree())
    print('TAP',w,p,flush=True)
    if p: sh('input tap %d %d'%p); time.sleep(4)
    return p
def shot(n):
    for _ in range(3):
        r=subprocess.run(['adb','shell','screencap -p /sdcard/s.png'],capture_output=True,text=True); subprocess.run(['adb','pull','/sdcard/s.png','/tmp/s.png'],capture_output=True)
        try: i=Image.open('/tmp/s.png').convert('RGB'); break
        except Exception as e: print('NOSHOT',n,e,r.stdout[:200],r.stderr[:200],flush=True); time.sleep(3)
    else: return
    i.resize((540,540*i.height//i.width)).save('/tmp/s.jpg',quality=78)
    print('@@ '+n+'.jpg'); b=base64.b64encode(open('/tmp/s.jpg','rb').read()).decode()
    for k in range(0,len(b),500): print(b[k:k+500])
    print('@@ end',flush=True)
def says(n): print('SAYS',n,re.findall(r' text="([^"]+)"',tree()),flush=True)
def main(page='home'): sh(f'am start -n {P}/.MainActivity --es page {page}'); time.sleep(8)
sh(f'pm grant {P} android.permission.RECORD_AUDIO'); sh('logcat -c')
main()
sh('am start -a android.settings.SETTINGS'); time.sleep(6)
sh(f'settings put secure voice_interaction_service {P}/{P}.assistant.AssistantService; settings put secure assistant {P}/{P}.assistant.AssistantService'); time.sleep(5)
print(sh('dumpsys window | grep -i "blur" | head'))
for n in ('e-over','e-over-saver'):
    sh('input keyevent 219'); time.sleep(3); shot(n); time.sleep(6); shot(n+'2'); says(n); sh('input keyevent 4'); time.sleep(3); sh('input keyevent 4'); time.sleep(2)
    sh('wm disable-blur 1'); sh('am start -a android.settings.SETTINGS'); time.sleep(4)
sh('wm disable-blur 0')
sh(f"am start -n {P}/.suggest.AskTextActivity -a android.intent.action.PROCESS_TEXT -t text/plain --es android.intent.extra.PROCESS_TEXT 'Hop nhom luc 15:00' --ez android.intent.extra.PROCESS_TEXT_READONLY true"); time.sleep(6); shot('e-text'); says('text'); sh('input keyevent 4'); time.sleep(3)
sh('wm size 1500x1700; wm density 400'); time.sleep(5); main(); shot('e-600'); says('600')
print('CRASHES', subprocess.run('adb logcat -d -b crash | tail -60',shell=True,capture_output=True,text=True).stdout)
