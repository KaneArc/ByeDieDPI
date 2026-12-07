/* Test stub: only what ws_window.c uses, same signatures as the real JNI C interface. */
#ifndef STUB_JNI_H
#define STUB_JNI_H
typedef int jint; typedef signed char jbyte; typedef unsigned char jboolean; typedef jint jsize;
typedef void *jobject; typedef jobject jbyteArray;
struct JNINativeInterface_;
typedef const struct JNINativeInterface_ *JNIEnv;
struct JNINativeInterface_ {
    jsize (*GetArrayLength)(JNIEnv *env, jbyteArray array);
    void (*GetByteArrayRegion)(JNIEnv *env, jbyteArray array, jsize start, jsize len, jbyte *buf);
};
#define JNIEXPORT
#define JNICALL
#endif
