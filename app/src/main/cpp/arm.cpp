#include <jni.h>
#include <sys/auxv.h>
#include <asm/hwcap.h>

extern "C" JNIEXPORT jboolean JNICALL
Java_com_x7_privateai_Engine_hasFastArm(JNIEnv *, jobject) {
    const auto arm = getauxval(AT_HWCAP);
    return (arm & HWCAP_ASIMDDP) && (arm & HWCAP_ASIMDHP) &&
           (getauxval(AT_HWCAP2) & HWCAP2_I8MM);
}
