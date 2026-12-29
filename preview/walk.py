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
    png=subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout
    open('/tmp/s.png','wb').write(png); i=Image.open('/tmp/s.png').convert('RGB'); i.resize((540,540*i.height//i.width)).save('/tmp/s.jpg',quality=78)
    print('@@ '+n+'.jpg'); b=base64.b64encode(open('/tmp/s.jpg','rb').read()).decode()
    for i in range(0,len(b),500): print(b[i:i+500])
    print('@@ end',flush=True)
def says(n): print('SAYS',n,re.findall(r' text="([^"]+)"',tree()),flush=True)
def main(page='home'): sh(f'am start -n {P}/.MainActivity --es page {page}'); time.sleep(8)
sh(f'pm grant {P} android.permission.RECORD_AUDIO'); sh('logcat -c')
main(); time.sleep(10); shot('e-home'); says('home')
f=find('Ask or tell Agent',tree())
if f: sh('input tap %d %d'%f); time.sleep(3); sh('input text olddraft'); time.sleep(2); tap('Search the web'); shot('e-draft'); sh('input keyevent 4'); time.sleep(2)
tap('Chats'); says('chats'); shot('e-chats'); tap('New chat'); says('new chat, must not have olddraft'); shot('e-new')
tap('Setup'); shot('e-setup'); says('setup')
for w in ['Speaking and listening','What Agent may use','Working in apps','Side key and “Okay Agent”','This phone']:
    if not find(w,tree()): sh('input swipe 500 1500 500 700 300'); time.sleep(2)
    if tap(w): says(w); shot('e-'+w.split()[0].lower()); sh('input keyevent 4'); time.sleep(3)
sh('input keyevent 4'); time.sleep(3); says('back home')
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
