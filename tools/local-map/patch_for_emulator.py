import struct,sys
b=bytearray(open(sys.argv[1],'rb').read()); n=0
off=struct.unpack_from('<Q',b,40)[0]; es,num=struct.unpack_from('<HH',b,58)
for i in range(num):
    t,fl=struct.unpack_from('<IQ',b,off+i*es+4); o,s=struct.unpack_from('<QQ',b,off+i*es+24)
    if fl&4 and t==1:
        for k in range(o,o+s-3,4):
            w=struct.unpack_from('<I',b,k)[0]
            if w&0xfffffc00 in (0x5ea1b800,0x7ea1b800): struct.pack_into('<I',b,k,w-0x50000000); n+=1
open(sys.argv[2],'wb').write(b); print(n,'patched')
