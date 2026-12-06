# Usage: set_landscape.py in.apk out.apk
# Sets every android:screenOrientation that is not 0 (landscape) to 0. Output is unsigned: sign it (see sign.sh).
import struct,sys,zipfile,shutil
src,dst=sys.argv[1],sys.argv[2]
z=zipfile.ZipFile(src); m=bytearray(z.read('AndroidManifest.xml'))
# find resource map chunk (0x0180) to learn which string index is android:screenOrientation (0x0101001e)
off=8; nameidx=None; n=0
while off<len(m):
    t,hs,sz=struct.unpack_from('<HHI',m,off)
    if t==0x0180:
        ids=struct.unpack_from('<%dI'%((sz-8)//4),m,off+8)
        nameidx=ids.index(0x0101001e)
    elif t==0x0102 and nameidx is not None:
        # start element: header 16 + ext
        ext=off+16
        attrStart,attrSize,attrCount=struct.unpack_from('<HHH',m,ext+8)
        a=ext+attrStart
        for i in range(attrCount):
            ns,name,raw,vsz,res0,vtype,data=struct.unpack_from('<IIIHBBI',m,a+i*attrSize)
            if name==nameidx and vtype==0x10 and data!=0:
                print('patch',data,'-> 0 at',a+i*attrSize); struct.pack_into('<I',m,a+i*attrSize+16,0); n+=1
    off+=sz
print('patched',n)
out=zipfile.ZipFile(dst,'w',zipfile.ZIP_DEFLATED)
for it in z.infolist():
    if it.filename.startswith('META-INF/'): continue
    out.writestr(it, m if it.filename=='AndroidManifest.xml' else z.read(it.filename))
out.close()
