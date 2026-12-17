// Link-time imports only. This file is never packaged in the APK.
// At runtime libjnigraphics.so supplies these public Android NDK APIs.
#include "jni.h"
typedef struct {
    uint32_t width, height, stride;
    int32_t format;
    uint32_t flags;
} BitmapInfo;
#ifdef IMPORT_STUB
#define BODY { return -1; }
#else
#define BODY ;
#endif
int AndroidBitmap_getInfo(JNIEnv *env, jobject bmp, BitmapInfo *info) BODY
int AndroidBitmap_lockPixels(JNIEnv *env, jobject bmp, void **pixels) BODY
int AndroidBitmap_unlockPixels(JNIEnv *env, jobject bmp) BODY
