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
print(shell('am','start','-W','-S','-n','com.wallpaperhub/.MainActivity'))
pause(4)
nodes=snap("library")
if tap(nodes,'轮播'):
    nodes=snap('flow')
    if tap(nodes,'轮播设置'):
        nodes=snap('sheet')
        if tap(nodes,'洗牌'):
            nodes=snap("shuffle")
            if tap(nodes,'收藏优先（加权洗牌）'):
                nodes=snap("weight3")
                if tap(nodes,'增加'): nodes=snap("weight4")
                if tap(nodes,'省电模式下继续播放动态壁纸'): nodes=snap('opt-in')
            shell('input','swipe',450,1810,450,457,500)
            nodes=snap("after-scroll")
        for _ in range(3):
            if not any(x.get('text')=='播放设置' or x.get('content-desc')=='Close sheet' for x in nodes): break
            shell('input','keyevent','BACK')
            nodes=snap('flow-back'+str(_))
if tap(nodes,'设置'):
    nodes=snap('settings')
    if tap(nodes,'主题与场景'): snap('theme')
shell("am","start","-a","android.service.wallpaper.CHANGE_LIVE_WALLPAPER","--ecn","android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT","com.wallpaperhub/.wallpaper.VideoWallpaperService")
pause(10)
nodes=snap("system-preview")
for i in range(6):
    (out/('video-%d.png'%i)).write_bytes(call('exec-out','screencap','-p'))
    pause(.45)
shell('input','keyevent','BACK')

(out/'engine-log.txt').write_text(call('logcat','-d','-s','WPH_TRACE','VideoWallpaperService','WallpaperService','WallpaperManagerService','AndroidRuntime').decode(errors='replace'))
(out/'crash-after.log').write_text(call('logcat','-b','crash','-d').decode(errors='replace'))
