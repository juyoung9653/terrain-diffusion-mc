#pragma once
#include <algorithm>
#include <array>

// Neither atan2 nor sin/cos needs to be reproduced in native code. Only the
// side of one random angular threshold matters. Near sector or draw boundaries,
// return the winning facet and let Java evaluate its original transcendentals.
static const std::array<float,65537>& tangentThresholds() {
    static const std::array<float,65537> table = [] {
        std::array<float,65537> a{};
        for(int k=0;k<=65536;k++) a[k] = float(std::tan(double(k)*(0.78539816339744830962/65536.0)));
        return a;
    }();
    return table;
}

// Return 8+heading for an unambiguous downhill step, otherwise 0..7 for Java.
static inline int routeChoice(const float *e, const float *g, int i, int w, uint32_t x, uint32_t z,
                              int facet, int a1, int a2, const float *threshold) {
    const int k1 = facet & 6;
    const int k2 = (k1 + (facet&1 ? 1 : -1)) & 7;
    const float a = e[i] - e[a1], b = e[a1] - e[a2];
    bool vertical = (k1&2) != 0;
    const bool clamped = b >= a && b > 0;
    const bool axial = b <= 0;
    const float score = axial ? a : clamped ? (e[i] - e[a2])/1.4142135623730951f : std::sqrt(a*a+b*b);
    uint32_t hash = x*0x9E3779B1u ^ z*0x85EBCA6Bu;
    hash ^= hash>>15; hash *= 0x2C1B3C6Du; hash ^= hash>>12; hash *= 0x297A2D39u; hash ^= hash>>15;
    if(g && score < 3.f) {
        // The reference takes sin/cos of a float-rounded angle. Reconstruct
        // its unit vector to within 4e-8 using double precision normalization.
        const double ac = axial || clamped ? 1. : double(a);
        const double bc = axial ? 0. : clamped ? 1. : double(b);
        const double inv = 1./std::sqrt(ac*ac + bc*bc);
        const double ca = ac*inv, sa = bc*inv;
        const double row = vertical ? (k1 == 2 ? ca : -ca) : (k2 < 4 ? sa : -sa);
        const double col = vertical ? (k2 == 1 || k2 == 7 ? sa : -sa) : (k1 == 0 ? ca : -ca);
        const float weight = 2.2f*std::min(1.f,(3.f-score)/(3.f-.8f));
        const double yv = row - weight*.5f*(g[i+w]-g[i-w]);
        const double xv = col - weight*.5f*(g[i+1]-g[i-1]);
        const double ax = std::abs(xv), ay = std::abs(yv);
        if (!(ax < 1.e8 && ay < 1.e8)) return facet;
        const bool dominantY = ay>ax;
        const double major = dominantY ? ay : ax, minor = dominantY ? ax : ay;
        // Sector and hash must both be stable under the component error above,
        // table rounding (<= 3e-8) and atan2/heading rounding. Give Java close calls.
        const double guard = 1.e-6*(1.+major);
        if (minor <= guard || major-minor <= guard) return facet;
        const int axis = dominantY ? (yv>0 ? 2 : 6) : (xv>0 ? 0 : 4);
        const bool forward = ((xv>0)==(yv>0)) != dominantY;
        const int corner = (axis + (forward ? 1 : -1)) & 7;
        const unsigned u = hash >> 16;
        const double cross = minor - major*threshold[forward ? u : 65536-u];
        if (std::abs(cross) <= guard) return facet;
        const int steps[8] = {1,w+1,w,w-1,-1,-w-1,-w,1-w};
        const int first = cross>0 ? corner : axis, other = cross>0 ? axis : corner;
        if (e[i+steps[first]] < e[i]) return 8+first;
        if (e[i+steps[other]] < e[i]) return 8+other;
    }
    bool diag = clamped;
    if (!clamped && !axial) {
        const double cross = double(b) - double(a)*threshold[hash & 0xffff];
        if (std::abs(cross) <= 1.e-6*double(a)) return facet;
        diag = cross > 0;
    }
    if (e[diag ? a2 : a1] < e[i]) return 8+(diag ? k2 : k1);
    if (e[diag ? a1 : a2] < e[i]) return 8+(diag ? k1 : k2);
    return facet;
}
