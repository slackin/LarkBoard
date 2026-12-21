import subprocess, json
from PIL import Image, ImageDraw
W,H,R=716,960,28
m=Image.new('L',(W,H),0); ImageDraw.Draw(m).rounded_rectangle((0,0,W-1,H-1),R,fill=255); m.save('mask.png')
X264=['-c:v','libx264','-preset','medium','-crf','16','-pix_fmt','yuv420p','-r','30']
def run(a): subprocess.run(['ffmpeg','-v','error','-y']+a,check=True)
def still(name,dur):
    run(['-loop','1','-t',str(dur),'-i',f'cards/{name}.png','-vf','format=yuv420p']+X264+[f'c_{name}.mp4'])
def scene(name,pieces,hold):
    f='[0:v]fps=30,crop=1080:1448:0:952,scale=716:960:flags=lanczos,split=%d'%len(pieces)+''.join(f'[s{i}]' for i in range(len(pieces)))+';'
    for i,(a,b,sp) in enumerate(pieces): f+=f'[s{i}]trim={a}:{b},setpts=(PTS-STARTPTS)/{sp}[p{i}];'
    f+=''.join(f'[p{i}]' for i in range(len(pieces)))+f'concat=n={len(pieces)}:v=1:a=0,fps=30,tpad=stop_mode=clone:stop_duration={hold},format=rgba[v];'
    f+='[2:v]format=gray[m];[v][m]alphamerge[vm];[1:v][vm]overlay=1055:60:shortest=1,format=yuv420p[out]'
    run(['-i','demo.mp4','-loop','1','-i',f'cards/{name}.png','-loop','1','-i','mask.png','-filter_complex',f,'-map','[out]','-t',str(round(hold+sum((b-a)/sp for a,b,sp in pieces),3))]+X264+[f'c_{name}.mp4'])
still('title',3); still('engines',4.5); still('outro',3.5)
scene('s1',[(2.4,6.5,1),(6.5,15.2,6),(15.2,19.0,1)],1.2)
scene('s2',[(19.0,20.0,1),(20.0,28.9,6),(28.9,32.4,1)],1.5)
scene('s3',[(45.4,48.0,1),(48.0,57.2,6),(57.2,61.0,1)],1.0)
order=['title','s1','s2','s3','engines','outro']
def dur(f): return float(subprocess.check_output(['ffprobe','-v','error','-show_entries','format=duration','-of','csv=p=0',f]))
ds=[dur(f'c_{n}.mp4') for n in order]; print(dict(zip(order,ds)))
X=0.5; inp=[]; [inp.extend(['-i',f'c_{n}.mp4']) for n in order]
f=''; last='[0:v]'; t=0
for i in range(1,len(order)):
    t+=ds[i-1]-X; out=f'[x{i}]'
    f+=f'{last}[{i}:v]xfade=transition=fade:duration={X}:offset={t:.3f}{out};'; last=out
total=sum(ds)-X*(len(order)-1)
f+=f'{last}fade=t=out:st={total-0.6:.3f}:d=0.6[v]'
run(inp+['-f','lavfi','-t',f'{total:.3f}','-i','anullsrc=r=48000:cl=stereo','-filter_complex',f,'-map','[v]','-map',f'{len(order)}:a','-c:a','aac','-b:a','128k','-shortest','-movflags','+faststart']+X264+['LarkBoard-promo.mp4'])
print('total',total)
