# Usage: set_target_sdk.py in.apk out.apk 26
# Changes android:targetSdkVersion in the compiled manifest (removes the "built for an older version of Android" popup).
# Output is unsigned: sign it (see sign.sh).
import struct,sys,zipfile
src,dst,newv=sys.argv[1],sys.argv[2],int(sys.argv[3])
z=zipfile.ZipFile(src); m=bytearray(z.read('AndroidManifest.xml'))
off=8; nameidx=None; n=0
while off<len(m):
    t,hs,sz=struct.unpack_from('<HHI',m,off)
    if t==0x0180:
        ids=struct.unpack_from('<%dI'%((sz-8)//4),m,off+8); nameidx=ids.index(0x01010270)
    elif t==0x0102 and nameidx is not None:
        ext=off+16
        attrStart,attrSize,attrCount=struct.unpack_from('<HHH',m,ext+8)
        a=ext+attrStart
        for i in range(attrCount):
            ns,name,raw,vsz,res0,vtype,data=struct.unpack_from('<IIIHBBI',m,a+i*attrSize)
            if name==nameidx and vtype==0x10:
                print('targetSdk',data,'->',newv); struct.pack_into('<I',m,a+i*attrSize+16,newv); n+=1
    off+=sz
assert n==1,n
out=zipfile.ZipFile(dst,'w',zipfile.ZIP_DEFLATED)
for it in z.infolist():
    if it.filename.startswith('META-INF/'): continue
    out.writestr(it, bytes(m) if it.filename=='AndroidManifest.xml' else z.read(it.filename))
out.close()
