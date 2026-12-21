import sys
css='''html,body{margin:0;width:1920px;height:1080px;overflow:hidden;font-family:"Segoe UI",Roboto,sans-serif}
body{background:linear-gradient(160deg,#5B8DEF,#2F4FC9);color:#fff}
.text{position:absolute;left:150px;top:0;bottom:0;width:830px;display:flex;flex-direction:column;justify-content:center}
.brand{display:flex;align-items:center;gap:18px;font-size:40px;font-weight:600;margin-bottom:54px;color:#fff}
.brand img{width:64px;height:64px}
h1{font-size:86px;line-height:1.05;margin:0 0 30px;letter-spacing:-2px}
p{font-size:44px;line-height:1.3;margin:0;color:#E6EDFF}
.slot{position:absolute;left:%dpx;top:%dpx;width:%dpx;height:%dpx;border-radius:36px;background:#1C2340;box-shadow:0 30px 80px rgba(10,20,60,.45)}
.center{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center}
.center img{width:220px;height:220px;margin-bottom:40px}
.center h1{font-size:120px}
.shot{position:absolute;right:150px;top:60px;border-radius:36px;overflow:hidden;border:10px solid #1C2340;box-shadow:0 30px 80px rgba(10,20,60,.45);line-height:0}
.shot img{height:940px}
'''
# video slot: video 715x960 at (1055,60); frame 10px around
VX,VY,VW,VH=1055,60,716,960
slot=css%(VX-10,VY-10,VW+20,VH+20)
def page(body): return '<!doctype html><html><head><meta charset="utf-8"><style>'+slot+'</style></head><body>'+body+'</body></html>'
brand='<div class="brand"><img src="assets/logo.svg">LarkBoard</div>'
def scene(h,p): return page('<div class="text">'+brand+'<h1>'+h+'</h1><p>'+p+'</p></div><div class="slot"></div>')
pages={
'title':page('<div class="center"><img src="assets/logo.svg"><h1>LarkBoard</h1><p>The voice keyboard that cleans up what you say.</p></div>'),
's1':scene('Talk.<br>LarkBoard types it.','Punctuation added, the “um”s and false starts taken out. Your words, kept.'),
's2':scene('Pro in one tap','Reworded to sound friendly and professional. Original is always one tap back.'),
's3':scene('Or just for fun','Pirate, Victorian, Shakespeare, Redneck and Gen&nbsp;Z.'),
'engines':page('<div class="text">'+brand+'<h1>Private by default</h1><p>Gemma runs on your phone, so what you say never leaves it. Or pick Gemini Nano, or Claude with your own key.</p></div><div class="shot"><img src="assets/4-engines.png"></div>'),
'outro':page('<div class="center"><img src="assets/logo.svg"><h1>LarkBoard</h1><p>Free. No ads. Open source.</p></div>'),
}
for k,v in pages.items(): open(k+'.html','w').write(v)
