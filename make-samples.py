#!/usr/bin/env python3
"""サンプル .sde を生成する"""
import json, zipfile, os
os.makedirs("samples", exist_ok=True)
BASE = dict(g=0,B=50,O=0,T=0,S=0,b=0,H=0,t=0,P=86,w=0,s=20,
            velocity=100,modulation=0,formantScale=1.0,intensity=100)
SAMPLES = [
  ("lisyn", "LiSyn", "1.0", "内蔵エンジンと同等の標準設定。", {}),
  ("soft", "LiSyn Soft", "1.0", "息多め・高域控えめの柔らかい声。子音もゆっくり。",
   dict(g=10,B=78,H=45,b=-25,O=15,s=35,velocity=85,P=92)),
  ("power", "LiSyn Power", "1.0", "張りと明瞭感を上げた力強い声。",
   dict(g=-12,B=32,T=45,S=40,b=20,O=25,velocity=115,P=95,intensity=110)),
]
for sid, name, ver, desc, over in SAMPLES:
    params = dict(BASE); params.update(over)
    engine = {"formatVersion":1,"id":sid,"name":name,"version":ver,
              "author":"SynDroid","type":"lisyn","description":desc,"params":params}
    path = f"samples/{sid}.sde"
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("engine.json", json.dumps(engine, ensure_ascii=False, indent=2))
        z.writestr("README.txt", f"{name} {ver}\n{desc}\n\nSynDroid .sde engine (type: lisyn)\n")
    print(path, os.path.getsize(path), "bytes")
