from PIL import Image
import subprocess, re, time, base64, os
P='io.github.andrewhnn.agent'; TRY=os.environ['TRY']; T=time.time()
def sh(c):
    try: return subprocess.run(['adb','shell',c],capture_output=True,text=True,timeout=25).stdout
    except subprocess.TimeoutExpired: return ''
def alive(): return 'yes' in sh('echo yes')
def shot(n):
    sh('screencap -p /sdcard/s.png'); subprocess.run(['timeout','20','adb','pull','/sdcard/s.png','/tmp/s.png'],capture_output=True)
    try: i=Image.open('/tmp/s.png').convert('RGB')
    except Exception: return
    i.resize((540,540*i.height//i.width)).save('/tmp/s.jpg',quality=78); b=base64.b64encode(open('/tmp/s.jpg','rb').read()).decode()
    print('@@ '+n+'.jpg'); [print(b[k:k+500]) for k in range(0,len(b),500)]; print('@@ end',flush=True)
log=subprocess.Popen('adb logcat -v time > /tmp/log.txt',shell=True)
sh('settings put global disable_window_blurs '+os.environ.get('NOBLUR','1')); sh(f'am start -n {P}/.MainActivity'); time.sleep(10)
ok=0
for k in range(int(os.environ.get('TIMES','6'))):
    sh(f"am start -n {P}/.suggest.AskTextActivity -a android.intent.action.PROCESS_TEXT -t text/plain --es try '{TRY}' --es android.intent.extra.PROCESS_TEXT 'Hop nhom luc 15:00' --ez android.intent.extra.PROCESS_TEXT_READONLY true"); time.sleep(5)
    if k==0: shot('t-'+os.environ['NOBLUR'])
    if not alive(): break
    ok+=1; sh('input keyevent 4'); time.sleep(2); (k==2 and sh('cmd uimode night yes'))
over=0
if alive() and os.environ.get('OVER'):
    sh(f'settings put secure voice_interaction_service {P}/{P}.assistant.AssistantService; settings put secure assistant {P}/{P}.assistant.AssistantService'); time.sleep(5)
    for k in range(int(os.environ.get('TIMES','6'))):
        sh('input keyevent 3'); time.sleep(2); sh('input keyevent 219'); time.sleep(5)
        if k==0: shot('o-'+os.environ['NOBLUR'])
        if not alive(): break
        over+=1; sh('input keyevent 4'); time.sleep(3)
print('RESULT try=%r text=%d over=%d alive=%s after %ds'%(TRY,ok,over,alive(),time.time()-T))
print(subprocess.run("grep -iE 'shader|pipeline|gfxstream|FATAL|Fatal signal' /tmp/log.txt | tail -15 | cut -c1-220",shell=True,capture_output=True,text=True).stdout)
log.kill()
