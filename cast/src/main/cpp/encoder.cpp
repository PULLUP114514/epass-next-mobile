#include <jni.h>
#include <x265.h>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <memory>
#include <vector>

namespace {
constexpr int width = 720, height = 1280;

struct Encoder {
    x265_encoder *codec = nullptr;
    x265_picture input{};
    std::vector<uint8_t> yuv = std::vector<uint8_t>(width * height * 3 / 2);
    int64_t pts = 0;
    ~Encoder() { if (codec) x265_encoder_close(codec); }
};

jbyteArray pack(JNIEnv *env, x265_nal *units, uint32_t count) {
    size_t length = 0;
    for (uint32_t i = 0; i < count; i++) length += units[i].sizeBytes;
    if (length > 1024 * 1024) return nullptr;
    auto result = env->NewByteArray(static_cast<jsize>(length));
    if (!result) return nullptr;
    jsize pos = 0;
    for (uint32_t i = 0; i < count; i++) {
        env->SetByteArrayRegion(result, pos, units[i].sizeBytes, reinterpret_cast<jbyte *>(units[i].payload));
        pos += units[i].sizeBytes;
    }
    return result;
}

jbyteArray encodeFrame(JNIEnv *env, Encoder *s) {
    x265_nal *units;
    uint32_t count;
    s->input.pts = s->pts++;
    if (x265_encoder_encode(s->codec, &units, &count, &s->input, nullptr) != 1) return nullptr;
    return pack(env, units, count);
}

// 像素中心对齐，负步长允许直接从旋转后的方向采样。
struct Tap { int a, b, weight; };

Tap tap(int dst, int dstSize, int srcSize, int stride) {
    int pos = std::clamp(int((2LL * dst + 1) * srcSize * 128 / dstSize) - 128,
                         0, (srcSize - 1) * 256);
    int i = pos >> 8;
    return {i * stride, std::min(i + 1, srcSize - 1) * stride, pos & 255};
}

void resize(const uint8_t *src, int w, int h, int dx, int dy, uint8_t *dst, int outW, int outH) {
    Tap cols[width];
    for (int x = 0; x < outW; ++x) cols[x] = tap(x, outW, w, dx);
    for (int y = 0; y < outH; ++y) {
        Tap row = tap(y, outH, h, dy);
        const auto *a = src + row.a, *b = src + row.b;
        for (int x = 0; x < outW; ++x) {
            Tap col = cols[x];
            int top = a[col.a] * (256 - col.weight) + a[col.b] * col.weight;
            int bottom = b[col.a] * (256 - col.weight) + b[col.b] * col.weight;
            *dst++ = uint8_t((top * (256 - row.weight) + bottom * row.weight + 32768) >> 16);
        }
    }
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_cc_iccmc_epass_cast_HevcEncoder_open(JNIEnv *, jclass, jboolean material, jint fps,
                                          jint matrix, jboolean fullRange) {
    if (fps < 1 || fps > 60) return 0;
    auto state = std::make_unique<Encoder>();
    x265_param p;
    if (x265_param_default_preset(&p, material ? "veryfast" : "ultrafast", "zerolatency") < 0)
        return 0;
    p.sourceWidth = width;
    p.sourceHeight = height;
    p.fpsNum = fps;
    p.fpsDenom = 1;
    // 同进程的投屏和素材会话必须使用相同的 CTU 尺寸。
    p.maxCUSize = 32;
    p.maxSlices = 1;
    p.bframes = 0;
    p.frameNumThreads = 1;
    p.bAnnexB = 1;
    p.logLevel = X265_LOG_NONE;
    if (material) {
        p.rc.rateControlMode = X265_RC_CRF;
        p.rc.rfConstant = 21;
        p.rc.vbvMaxBitrate = 14000;
        p.rc.vbvBufferSize = 14000;
        p.keyframeMax = fps * 2;
        p.maxNumReferences = 2;
        p.bOpenGOP = 0;
        p.bRepeatHeaders = 0;
        p.bEmitInfoSEI = 0;
        p.vui.bEnableVideoSignalTypePresentFlag = 1;
        p.vui.bEnableVideoFullRangeFlag = fullRange;
        if (matrix) {
            p.vui.bEnableColorDescriptionPresentFlag = 1;
            p.vui.matrixCoeffs = matrix;
            p.vui.colorPrimaries = matrix;
            p.vui.transferCharacteristics = matrix == 9 ? 14 : 1;
        }
        std::strcpy(p.numaPools, "4");
    } else {
        p.rc.rateControlMode = X265_RC_ABR;
        p.rc.bitrate = 1800;
        p.rc.vbvMaxBitrate = 2400;
        p.rc.vbvBufferSize = 1200;
        p.keyframeMax = 30;
        p.bRepeatHeaders = 1;
        std::strcpy(p.numaPools, "2");
    }
    state->codec = x265_encoder_open(&p);
    if (!state->codec) return 0;
    x265_picture_init(&p, &state->input);
    auto *y = state->yuv.data();
    state->input.planes[0] = y;
    state->input.planes[1] = y + width * height;
    state->input.planes[2] = y + width * height * 5 / 4;
    state->input.stride[0] = width;
    state->input.stride[1] = state->input.stride[2] = width / 2;
    return reinterpret_cast<jlong>(state.release());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cc_iccmc_epass_cast_HevcEncoder_rgba(JNIEnv *env, jclass, jlong handle,
                                               jobject rgba, jint rowStride, jint pixelStride) {
    auto *s = reinterpret_cast<Encoder *>(handle);
    auto *src = static_cast<const uint8_t *>(env->GetDirectBufferAddress(rgba));
    if (!s || !src || pixelStride != 4 || rowStride < width * 4 ||
        env->GetDirectBufferCapacity(rgba) < int64_t(height - 1) * rowStride + width * 4)
        return nullptr;
    auto *y = s->yuv.data(), *u = y + width * height, *v = u + width * height / 4;
    for (int j = 0; j < height; j++) {
        const uint8_t *px = src + int64_t(j) * rowStride;
        for (int i = 0; i < width; i++, px += 4) {
            const int r = px[0], g = px[1], b = px[2];
            *y++ = uint8_t(((66*r + 129*g + 25*b + 128) >> 8) + 16);
            if (!(j & 1) && !(i & 1)) {
                *u++ = uint8_t(((-38*r - 74*g + 112*b + 128) >> 8) + 128);
                *v++ = uint8_t(((112*r - 94*g - 18*b + 128) >> 8) + 128);
            }
        }
    }
    return encodeFrame(env, s);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_cc_iccmc_epass_cast_HevcEncoder_scalePlane(JNIEnv *env, jclass, jlong handle, jint index,
                                               jobject buffer, jint row, jint pixel, jint left,
                                               jint top, jint w, jint h, jint rotation) {
    auto *s = reinterpret_cast<Encoder *>(handle);
    auto *src = static_cast<const uint8_t *>(env->GetDirectBufferAddress(buffer));
    if (!s || !src || index < 0 || index > 2 || left < 0 || top < 0 || w < 1 || h < 1 ||
        w > 32768 || h > 32768 || row <= 0 || pixel <= 0) return false;
    int64_t lastX = (int64_t(left) + w - 1) * pixel;
    int64_t lastY = (int64_t(top) + h - 1) * row;
    if (lastX >= row || lastY + lastX >= env->GetDirectBufferCapacity(buffer)) return false;
    src += top * row + left * pixel;
    int dx = pixel, dy = row;
    switch (rotation) {
    case 0: break;
    case 90:
        src += (h - 1) * row;
        dx = -row; dy = pixel;
        std::swap(w, h);
        break;
    case 180:
        src += (h - 1) * row + (w - 1) * pixel;
        dx = -pixel; dy = -row;
        break;
    case 270:
        src += (w - 1) * pixel;
        dx = row; dy = -pixel;
        std::swap(w, h);
        break;
    default: return false;
    }
    int div = index == 0 ? 1 : 2;
    resize(src, w, h, dx, dy, static_cast<uint8_t *>(s->input.planes[index]), width / div, height / div);
    return true;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cc_iccmc_epass_cast_HevcEncoder_headers(JNIEnv *env, jclass, jlong handle) {
    auto *s = reinterpret_cast<Encoder *>(handle);
    x265_nal *units;
    uint32_t count;
    if (!s || x265_encoder_headers(s->codec, &units, &count) < 0) return nullptr;
    return pack(env, units, count);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cc_iccmc_epass_cast_HevcEncoder_encode(JNIEnv *env, jclass, jlong handle) {
    return handle ? encodeFrame(env, reinterpret_cast<Encoder *>(handle)) : nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_cc_iccmc_epass_cast_HevcEncoder_release(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Encoder *>(handle);
}
