// Fused AVX2 facet scores. Build with strict FP, including subnormals. No FMA.
#include <immintrin.h>
#include <intrin.h>
#include <cstdint>
#include <cmath>
#include <cstring>
#include "steer.h"

extern "C" __declspec(dllexport) int td_facets_v2(const float *e, int h, int w, unsigned char *choice,
                                                const float *guide, int i0, int j0, int steer) {
    int regs[4];
    __cpuid(regs,1);
    if ((regs[2] & 0x18000000) != 0x18000000 || (_xgetbv(0)&6) != 6) return 0;
    __cpuidex(regs,7,0);
    if (!(regs[1]&32) || (_mm_getcsr() & (0x8040|0x6000))) return 0;
    if (!e || !choice || w < 10 || h < 3 || int64_t(w)*h > INT32_MAX) return 0;
    const float *table = steer ? tangentThresholds().data() : nullptr;
    const int one[] = {1,1,w,w,-1,-1,-w,-w};
    const int two[] = {1-w,1+w,1+w,w-1,w-1,-1-w,-1-w,1-w};
    const __m256 z = _mm256_setzero_ps();
    const __m256 diag = _mm256_set1_ps(1.4142135623730951f);
    const __m256 lim = _mm256_set1_ps(1000000.f);
    const __m256 tiny = _mm256_set1_ps(1.e-30f);
    const __m256 sign = _mm256_set1_ps(-0.f);
    for(int r=1; r<h-1; ++r) {
        for(int col=1; ; col+=8) {
            int c = col < w-9 ? col : w-9;
            int i = r*w+c;
            __m256 e0 = _mm256_loadu_ps(e+i);
            if (_mm256_movemask_ps(_mm256_cmp_ps(e0,z,_CMP_GT_OQ))) {
                __m256 best = z;
                __m256i ids = _mm256_set1_epi32(-1);
                __m256 invalid = _mm256_cmp_ps(_mm256_andnot_ps(sign,e0),lim,_CMP_NLE_UQ);
                // For 0 < s2 < s1, the two float operands differ by at least
                // 2^-24 relative. Their angle rounds strictly below float(pi/4).
                // Recheck extreme values and tiny s2 via the original Java loop.
                for(int f=0; f<8; ++f) {
                    __m256 e1 = _mm256_loadu_ps(e+i+one[f]);
                    __m256 e2 = _mm256_loadu_ps(e+i+two[f]);
                    __m256 s1 = _mm256_sub_ps(e0,e1);
                    __m256 s2 = _mm256_sub_ps(e1,e2);
                    invalid = _mm256_or_ps(invalid, _mm256_cmp_ps(_mm256_andnot_ps(sign,e1),lim,_CMP_NLE_UQ));
                    invalid = _mm256_or_ps(invalid, _mm256_cmp_ps(_mm256_andnot_ps(sign,e2),lim,_CMP_NLE_UQ));
                    __m256 pos = _mm256_cmp_ps(s2,z,_CMP_GT_OQ);
                    invalid = _mm256_or_ps(invalid, _mm256_and_ps(pos,_mm256_cmp_ps(s2,tiny,_CMP_LT_OQ)));
                    __m256 inside = _mm256_sqrt_ps(_mm256_add_ps(_mm256_mul_ps(s1,s1),_mm256_mul_ps(s2,s2)));
                    __m256 outside = _mm256_div_ps(_mm256_sub_ps(e0,e2),diag);
                    __m256 sl = _mm256_blendv_ps(inside,outside,_mm256_cmp_ps(s2,s1,_CMP_GE_OQ));
                    sl = _mm256_blendv_ps(s1,sl,pos);
                    __m256 wins = _mm256_cmp_ps(sl,best,_CMP_GT_OQ);
                    best = _mm256_blendv_ps(best,sl,wins);
                    ids = _mm256_blendv_epi8(ids,_mm256_set1_epi32(f),_mm256_castps_si256(wins));
                }
                ids = _mm256_or_si256(ids,_mm256_castps_si256(invalid));
                __m128i v16 = _mm_packs_epi32(_mm256_castsi256_si128(ids),_mm256_extracti128_si256(ids,1));
                _mm_storel_epi64(reinterpret_cast<__m128i*>(choice+i),_mm_packs_epi16(v16,v16));
            } else {
                memset(choice+i,0xff,8);
            }
            if (steer) {
                for (int j=0; j<8; ++j) {
                    const int k=i+j, f=choice[k];
                    if (f < 8 && e[k] > 0) choice[k] = static_cast<unsigned char>(routeChoice(
                        e,guide,k,w,uint32_t(j0)+c+j,uint32_t(i0)+r,f,k+one[f],k+two[f],table));
                }
            }
            if(c == w-9) break;
        }
    }
    return 1;
}

extern "C" __declspec(dllexport) int td_post_stencil(const float* source, int h, int w, float* target) {
    if (!source || !target || h < 1 || w < 1 || h > 2048 || w > 2048
            || (_mm_getcsr() & 0xe040u) != 0) return 0;
    const int stride = w + 4;
    const int weights[] = {1,4,6,4,1};
    const __m256 limit = _mm256_set1_ps(1.f);
    const __m256 sign = _mm256_set1_ps(-0.f);
    // The Java terrainLandform is in [0,1]. Preserve Java handling for all
    // unexpected input, including raw NaNs, by asking it to run the original loop.
    int k = 0;
    for (; k + 8 <= (h + 4)*stride; k += 8) {
        const __m256 v = _mm256_andnot_ps(sign, _mm256_loadu_ps(source + k));
        if (_mm256_movemask_ps(_mm256_cmp_ps(v, limit, _CMP_LE_OQ)) != 255) return 0;
    }
    for (; k < (h + 4)*stride; k++) if (!(source[k] >= -1 && source[k] <= 1)) return 0;

    for (int z = 0; z < h; z++) {
        int x = 0;
        for (; x + 8 <= w; x += 8) {
            __m256 total = _mm256_setzero_ps();
            for (int dz = 0; dz < 5; dz++) {
                const __m256 vz = _mm256_set1_ps(static_cast<float>(weights[dz]));
                const float* row = source + (z + dz) * stride + x;
                for (int dx = 0; dx < 5; dx++) {
                    const __m256 vx = _mm256_set1_ps(static_cast<float>(weights[dx]));
                    total = _mm256_add_ps(total, _mm256_mul_ps(_mm256_mul_ps(_mm256_loadu_ps(row+dx), vx), vz));
                }
            }
            _mm256_storeu_ps(target + z*w + x, _mm256_mul_ps(total, _mm256_set1_ps(1.0f / 256.0f)));
        }
        for (; x < w; x++) {
            float total = 0;
            for (int dz = 0; dz < 5; dz++) for (int dx = 0; dx < 5; dx++)
                total += source[(z+dz)*stride+x+dx] * weights[dx] * weights[dz];
            target[z*w+x] = total / 256.f;
        }
    }
    return 1;
}
