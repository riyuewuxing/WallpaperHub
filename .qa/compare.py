from pathlib import Path
import re,subprocess,time
import xml.etree.ElementTree as et
out=Path('out')
def call(*args):
    return subprocess.check_output(['adb',*map(str,args)],timeout=35)
def shell(*args):
    return call('shell',*args).decode().strip()
def pause(t=1.4): time.sleep(t)
def snap(name,xml=True):
    pause()
    (out/(name+'.png')).write_bytes(call('exec-out','screencap','-p'))
    if xml:
        for _ in range(3):
            try:
                shell('uiautomator','dump','/sdcard/screen.xml')
                s=shell('cat','/sdcard/screen.xml'); nodes=list(et.fromstring(s).iter('node'))
                (out/(name+'.xml')).write_text(s)
                print(name,[(x.get('text') or x.get('content-desc'))[:26] for x in nodes if x.get('text') or x.get('content-desc')][:25],flush=True)
                return nodes
            except Exception as e: print(e)
    return []
def tap(nodes,name):
    candidates=[x for x in nodes if name in [x.get('text'),x.get('content-desc')]]
    if not candidates:
        print('missing',name,flush=True);return False
    a,b,c,d=map(int,re.findall('[0-9]+',candidates[-1].get('bounds')))
    shell('input','tap',(a+c)//2,(b+d)//2);return True
def start(tag):
    stats=[]
    for i in range(5):
        txt=shell('am','start','-W','-S','-n','com.wallpaperhub/.MainActivity')
        print(txt,flush=True)
        stats.append(txt);pause(1.7)
    (out/(tag+'-startup.txt')).write_text('\n'.join(stats))
import sys
label=sys.argv[1]
start(label)
nodes=snap(label+"-library")
shell("dumpsys","gfxinfo","com.wallpaperhub","reset")
for y1,y2 in [(1740,520)]*4+[(520,1740)]*4:
    shell('input','swipe',502,y1,502,y2,350);pause(.34)
(out/(label+'-frames.txt')).write_text(shell("dumpsys","gfxinfo","com.wallpaperhub"))
(out/(label+'-mem.txt')).write_text(shell("dumpsys","meminfo","com.wallpaperhub"))
if tap(nodes,'轮播'):
    nodes=snap(label+'-flow')
    if tap(nodes,'轮播设置'):
        snap(label+'-sheet')
        shell('input','swipe',470,2000,470,415,540)
        snap(label+'-sheet-scroll')
