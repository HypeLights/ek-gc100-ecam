"""Verify the JPEG word writer against an independent single-bit implementation.
Run from the project root with Python 3 and ECAM_ZIG set to the Zig compiler.
"""
from pathlib import Path
import subprocess,os
src=Path("src/main/native/encode.h").read_text()
start=src.index("typedef struct {\n    Byte *bytes;")
writer=src[start:src.index("static inline int emitSymbol",start)]
pad=src[src.index("    int pad=(32-s.pending)"):src.index("    out[s.n++]=255; out[s.n++]=217;")]
code="""
#include <stdio.h>
#include <string.h>
#include <assert.h>
typedef unsigned char Byte;
"""+writer+"""
static int finish(Stream s,Byte *out,int cap) {
"""+pad+"""
    return s.n;
}
static unsigned seed=104;
static unsigned randomWord(void) { return seed=1664525u*seed+1013904223u; }
int main(void) {
    Byte out[32768],expected[32768];
    unsigned all=0;
    for (int j=0;j<3200;j++){
        Stream s={out,0,sizeof(out),0,0,0};
        unsigned byte=0;
        int n=0,pending=0,total=0;
        for(int i=0;i<j%513+1;i++){
            int w=1+(randomWord()%27);
            unsigned mask=(1u<<w)-1;
            unsigned v=(j%6==0)?mask:(j%6==1)?0:randomWord()&mask;
            assert(put(&s,v,w));total+=w;
            assert(s.used==total);
            for (int k=w-1;k>=0;k--){
                byte=(byte<<1)|((v>>k)&1);
                if(++pending==8){
                    expected[n++]=byte;
                    if(byte==255)expected[n++]=0;
                    byte=0;pending=0;
                }
            }
        }
        all|=1u<<s.pending;
        if(pending){
            byte=byte<<(8-pending)|((1u<<(8-pending))-1);
            expected[n++]=byte;
            if(byte==255)expected[n++]=0;
        }
        assert(finish(s,out,sizeof(out))==n);
        assert(!memcmp(expected,out,n));
    }
    assert(all==0xffffffffu);
    for(int cap=0;cap<1024;cap++){
        memset(out,99,sizeof(out));
        Stream s={out,0,cap,0,0,0};
        for(int i=0;i<1000 && put(&s,0x7ffffff,27);i++) {}
        finish(s,out,cap);
        for(int i=cap;i<cap+12;i++) assert(out[i]==99);
    }
    puts("PASS 3200 streams, 32 bit offsets, 1024 capacity guards");
    return 0;
}
"""
out=Path('build')
out.mkdir(exist_ok=True)
(out/'entropy-test.c').write_text(code)
exe=(out/'entropy-test.exe').resolve()
subprocess.run([os.environ['ECAM_ZIG'],'cc','-O2',str(out/'entropy-test.c'),'-o',str(exe)],check=True)
subprocess.run([str(exe)],check=True)
