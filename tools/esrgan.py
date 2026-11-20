"""Real-ESRGAN (x4plus anime 6B) inference on CPU, tiled.

Weights: RealESRGAN_x4plus_anime_6B.pth from the Real-ESRGAN v0.2.2.4 release
(set ESRGAN_WEIGHTS to its path). Usage: esrgan.py in.png out.png
"""
import sys, torch, torch.nn as nn, torch.nn.functional as F, numpy as np
from PIL import Image
class RDB(nn.Module):
    def __init__(s, nf=64, gc=32):
        super().__init__()
        s.conv1=nn.Conv2d(nf,gc,3,1,1); s.conv2=nn.Conv2d(nf+gc,gc,3,1,1); s.conv3=nn.Conv2d(nf+2*gc,gc,3,1,1)
        s.conv4=nn.Conv2d(nf+3*gc,gc,3,1,1); s.conv5=nn.Conv2d(nf+4*gc,nf,3,1,1); s.lrelu=nn.LeakyReLU(0.2,True)
    def forward(s,x):
        x1=s.lrelu(s.conv1(x)); x2=s.lrelu(s.conv2(torch.cat((x,x1),1))); x3=s.lrelu(s.conv3(torch.cat((x,x1,x2),1)))
        x4=s.lrelu(s.conv4(torch.cat((x,x1,x2,x3),1))); x5=s.conv5(torch.cat((x,x1,x2,x3,x4),1)); return x5*0.2+x
class RRDB(nn.Module):
    def __init__(s,nf,gc=32):
        super().__init__(); s.rdb1=RDB(nf,gc); s.rdb2=RDB(nf,gc); s.rdb3=RDB(nf,gc)
    def forward(s,x): return s.rdb3(s.rdb2(s.rdb1(x)))*0.2+x
class Net(nn.Module):
    def __init__(s,nb=6,nf=64):
        super().__init__()
        s.conv_first=nn.Conv2d(3,nf,3,1,1); s.body=nn.Sequential(*[RRDB(nf) for _ in range(nb)]); s.conv_body=nn.Conv2d(nf,nf,3,1,1)
        s.conv_up1=nn.Conv2d(nf,nf,3,1,1); s.conv_up2=nn.Conv2d(nf,nf,3,1,1); s.conv_hr=nn.Conv2d(nf,nf,3,1,1); s.conv_last=nn.Conv2d(nf,3,3,1,1)
        s.lrelu=nn.LeakyReLU(0.2,True)
    def forward(s,x):
        f=s.conv_first(x); f=f+s.conv_body(s.body(f))
        f=s.lrelu(s.conv_up1(F.interpolate(f,scale_factor=2,mode='nearest')))
        f=s.lrelu(s.conv_up2(F.interpolate(f,scale_factor=2,mode='nearest')))
        return s.conv_last(s.lrelu(s.conv_hr(f)))
_net=None
def net():
    global _net
    if _net is None:
        import os
        m=Net(); sd=torch.load(os.environ.get("ESRGAN_WEIGHTS", os.path.join(os.path.dirname(__file__), "anime6B.pth")), map_location="cpu")
        sd=sd.get('params_ema',sd.get('params',sd)); m.load_state_dict(sd,strict=True); m.eval(); _net=m
    return _net
@torch.no_grad()
def upscale(img: np.ndarray, tile=192, pad=12) -> np.ndarray:
    """img: HxWx3 uint8 RGB → 4x uint8"""
    x=torch.from_numpy(img.astype(np.float32)/255).permute(2,0,1)[None]
    _,_,h,w=x.shape; out=torch.zeros(1,3,h*4,w*4)
    for y0 in range(0,h,tile):
        for x0 in range(0,w,tile):
            y1=min(h,y0+tile); x1=min(w,x0+tile)
            ya=max(0,y0-pad); xa=max(0,x0-pad); yb=min(h,y1+pad); xb=min(w,x1+pad)
            o=net()(x[:,:,ya:yb,xa:xb])
            out[:,:,y0*4:y1*4,x0*4:x1*4]=o[:,:,(y0-ya)*4:(y0-ya+y1-y0)*4,(x0-xa)*4:(x0-xa+x1-x0)*4]
    return (out[0].clamp(0,1).permute(1,2,0).numpy()*255+0.5).astype(np.uint8)
if __name__=='__main__':
    import time; t=time.time()
    a=np.array(Image.open(sys.argv[1]).convert('RGB'))
    Image.fromarray(upscale(a)).save(sys.argv[2]); print('done',time.time()-t)
