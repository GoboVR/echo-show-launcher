# Usage: add_max_aspect.py in.apk out.apk 2.4
# Adds <meta-data android:name="android.max_aspect" android:value="2.4"/> to the compiled manifest, so Android does not
# letterbox an old game to 16:9 on a wider screen. Output is unsigned: sign it (see sign.sh).
import struct,sys,zipfile
src,dst,val=sys.argv[1],sys.argv[2],float(sys.argv[3])
z=zipfile.ZipFile(src); m=z.read('AndroidManifest.xml')
u32=lambda b,o:struct.unpack_from('<I',b,o)[0]
assert struct.unpack_from('<H',m,8)[0]==1
sp=8; spsize=u32(m,sp+4); cnt=u32(m,sp+8); assert u32(m,sp+12)==0
flags=u32(m,sp+16); sstart=u32(m,sp+20); utf8=bool(flags&0x100)
offs=[u32(m,sp+28+4*i) for i in range(cnt)]
def getstr(i):
    p=sp+sstart+offs[i]
    if utf8:
        l=m[p]; p+=1 if l<0x80 else 2
        l2=m[p]; p+=1
        if l2&0x80: l2=((l2&0x7f)<<8)|m[p]; p+=1
        return bytes(m[p:p+l2]).decode('utf8')
    l=struct.unpack_from('<H',m,p)[0]; return bytes(m[p+2:p+2+2*l]).decode('utf-16le')
strs=[getstr(i) for i in range(cnt)]
# chunks after pool
chunks=[]; o=sp+spsize
while o<len(m):
    t,hs,sz=struct.unpack_from('<HHI',m,o); chunks.append([t,bytearray(m[o:o+sz])]); o+=sz
ids=None
for c in chunks:
    if c[0]==0x0180: ids=list(struct.unpack_from('<%dI'%((len(c[1])-8)//4),c[1],8))
assert ids is not None
def shift(k):
    def adj(b,off):
        v=u32(b,off)
        if v!=0xffffffff and v>=k: struct.pack_into('<I',b,off,v+1)
    for t,b in chunks:
        if t in (0x0100,0x0101): adj(b,12); adj(b,16); adj(b,20)
        elif t==0x0102:
            adj(b,12); adj(b,16); adj(b,20)
            astart,asize,acount=struct.unpack_from('<HHH',b,16+8)
            for i in range(acount):
                a=16+astart+i*asize
                adj(b,a); adj(b,a+4); adj(b,a+8)
                if b[a+15]==0x03: adj(b,a+16)
        elif t==0x0103: adj(b,12); adj(b,16); adj(b,20)
        elif t==0x0104: adj(b,12); adj(b,16)
def ensure_attr(resid,text):
    if resid in ids: return ids.index(resid)
    k=len(ids); shift(k); strs.insert(k,text); ids.append(resid); return k
def add_str(text):
    if text in strs[len(ids):]: return strs.index(text,len(ids))
    strs.append(text); return len(strs)-1
name_i=ensure_attr(0x01010003,'name'); value_i=ensure_attr(0x01010024,'value')
md_i=add_str('meta-data'); val_i=add_str('android.max_aspect')
app_i=strs.index('application')
ns_uri=None
for t,b in chunks:
    if t==0x0100: ns_uri=u32(b,20); break
assert ns_uri is not None
fb=struct.unpack('<I',struct.pack('<f',val))[0]
start=struct.pack('<HHIIi',0x0102,16,76,0,-1)+struct.pack('<iiHHHHHH',-1,md_i,0x14,0x14,2,0,0,0)
start+=struct.pack('<IIIHBBI',ns_uri,name_i,val_i,8,0,0x03,val_i)
start+=struct.pack('<IIIHBBI',ns_uri,value_i,0xffffffff,8,0,0x04,fb)
end=struct.pack('<HHIIi',0x0103,16,24,0,-1)+struct.pack('<ii',-1,md_i)
pos=None
for idx,(t,b) in enumerate(chunks):
    if t==0x0103 and struct.unpack_from('<i',b,20)[0]==app_i: pos=idx
assert pos is not None
chunks.insert(pos,[0x0102,bytearray(start)]); chunks.insert(pos+1,[0x0103,bytearray(end)])
# rebuild resource map
for c in chunks:
    if c[0]==0x0180: c[1]=bytearray(struct.pack('<HHI',0x0180,8,8+4*len(ids))+struct.pack('<%dI'%len(ids),*ids))
# rebuild string pool
def enc(s):
    if utf8:
        b=s.encode(); cl=len(s.encode('utf-16le'))//2
        L=lambda n: bytes([n]) if n<0x80 else bytes([0x80|(n>>8),n&0xff])
        return L(cl)+L(len(b))+b+b'\0'
    return struct.pack('<H',len(s))+s.encode('utf-16le')+b'\0\0'
blob=bytearray(); noffs=[]
for s in strs: noffs.append(len(blob)); blob+=enc(s)
blob+=b'\0'*((-len(blob))%4)
sstart2=28+4*len(strs)
pool=struct.pack('<HHIIIIII',1,28,sstart2+len(blob),len(strs),0,flags,sstart2,0)+struct.pack('<%dI'%len(strs),*noffs)+bytes(blob)
body=pool+b''.join(bytes(b) for t,b in chunks)
out=bytearray(m[:8])+body; struct.pack_into('<I',out,4,len(out))
zo=zipfile.ZipFile(dst,'w',zipfile.ZIP_DEFLATED)
for it in z.infolist():
    if it.filename.startswith('META-INF/'): continue
    zo.writestr(it, bytes(out) if it.filename=='AndroidManifest.xml' else z.read(it.filename))
zo.close(); print('ok name',name_i,'value',value_i,'md',md_i)
