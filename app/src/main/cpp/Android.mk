LOCAL_PATH:= $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := libtermux-bootstrap
LOCAL_SRC_FILES := termux-bootstrap-zip.S termux-bootstrap.c
# .incbin inputs are not discovered by the assembler's dependency scanner.
# Include the validated archive digest in the compile command so ndk-build/AGP
# invalidate cached native objects whenever the actual runtime changes.
LOCAL_CFLAGS += -DMOBILE_RELAY_BOOTSTRAP_SHA256=$(shell cat $(LOCAL_PATH)/bootstrap-aarch64.sha256)
include $(BUILD_SHARED_LIBRARY)
