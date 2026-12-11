import struct,sys
a,b,out=sys.argv[1:4]
slices=[(0x0100000c,0,a),(0x01000007,3,b)]  # arm64, x86_64-all
ALIGN=14
hdr=struct.pack('>II',0xcafebabe,len(slices))
off=len(hdr)+len(slices)*20
data=b''; ents=b''
for cpu,sub,p in slices:
    d=open(p,'rb').read()
    pad=(-off)%(1<<ALIGN)
    off+=pad
    data+=b'\0'*pad+d
    ents+=struct.pack('>IIIII',cpu,sub,off,len(d),ALIGN)
    off+=len(d)
open(out,'wb').write(hdr+ents+data)
print("wrote",out,len(hdr+ents+data))
