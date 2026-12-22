package com.cinemavoice.pro.gl

enum class CinematicFilter(val id: Int, val labelAr: String) {
    IPHONE_PRO(0, "آيفون 16 برو"),
    IPHONE_PORTRAIT(1, "آيفون بورتريه"),
    IPHONE_WARM(2, "آيفون دافئ"),
    IPHONE_COOL(3, "آيفون نقي بارد"),
    IPHONE_CINEMA(4, "سينما آيفون"),
    SILVER_NOIR(5, "أبيض وأسود برو"),
    ORIGINAL(6, "أصلي")
}

object GlFilters {
    const val VERTEX_SHADER = """
        attribute vec4 aPosition;
        attribute vec4 aTexCoord;
        uniform mat4 uTexMatrix;
        uniform float uMirrorX;
        uniform vec2 uCropScale;
        varying vec2 vTexCoord;
        void main() {
            vec4 pos = aPosition;
            pos.x = mix(pos.x, -pos.x, uMirrorX);
            pos.xy *= uCropScale;
            gl_Position = pos;
            vTexCoord = (uTexMatrix * aTexCoord).xy;
        }
    """

    const val FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;

        uniform samplerExternalOES uTexture;
        uniform float uBeauty;
        uniform int uFilter;
        uniform vec2 uTexelSize;

        varying vec2 vTexCoord;

        // Soft filmic tone curve inspired by Apple Smart HDR highlight roll-off
        vec3 smartHdrCurve(vec3 x) {
            return x * (1.0 + x * 0.14) / (1.0 + x * 0.22);
        }

        // Remove typical indoor yellow/green LED tint slightly for true Apple white balance
        vec3 cleanIndoorWB(vec3 col, float amount) {
            vec3 balanced = col * vec3(1.00 - 0.03 * amount, 1.00 - 0.025 * amount, 1.00 + 0.075 * amount);
            return clamp(balanced, 0.0, 1.0);
        }

        // Gentle texture-preserving skin refinement (keeps real skin detail, avoids plastic look)
        vec3 skinBeauty(vec2 uv, vec3 baseColor, float strength) {
            if (strength <= 0.01) return baseColor;

            vec3 sum = baseColor * 0.30;
            float weightSum = 0.30;

            vec2 offsets[8];
            offsets[0] = vec2(-1.8, 0.0);
            offsets[1] = vec2(1.8, 0.0);
            offsets[2] = vec2(0.0, -1.8);
            offsets[3] = vec2(0.0, 1.8);
            offsets[4] = vec2(-1.3, -1.3);
            offsets[5] = vec2(1.3, -1.3);
            offsets[6] = vec2(-1.3, 1.3);
            offsets[7] = vec2(1.3, 1.3);

            for (int i = 0; i < 8; i++) {
                vec3 sc = texture2D(uTexture, uv + offsets[i] * uTexelSize).rgb;
                float diff = length(sc - baseColor);
                float w = exp(-(diff * diff) / 0.010) * 0.0875;
                sum += sc * w;
                weightSum += w;
            }
            vec3 smoothed = sum / weightSum;

            float skinMask = smoothstep(0.07, 0.24, baseColor.r - baseColor.b) *
                             smoothstep(0.015, 0.16, baseColor.r - baseColor.g);
            float blendAmt = strength * mix(0.10, 0.62, skinMask);

            vec3 result = mix(baseColor, smoothed, blendAmt);
            // Very subtle luminous healthy glow without washing out contrast
            vec3 lifted = pow(max(result, vec3(0.001)), vec3(1.0 - strength * 0.065));
            return clamp(lifted, 0.0, 1.0);
        }

        vec3 applyVibrance(vec3 col, float amount) {
            float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
            float mx = max(col.r, max(col.g, col.b));
            float mn = min(col.r, min(col.g, col.b));
            float sat = mx - mn;
            float factor = 1.0 + amount * (1.0 - sat);
            return clamp(mix(vec3(luma), col, factor), 0.0, 1.0);
        }

        vec3 applyIPhoneStyle(vec3 col, int filterId) {
            if (filterId == 6) {
                return col; // Original raw camera
            }

            vec3 outCol = col;
            if (filterId == 0) {
                // iPhone 16 Pro Natural (clean WB, lifted shadows, Apple Smart HDR roll-off)
                outCol = cleanIndoorWB(outCol, 0.85);
                outCol = pow(max(outCol, vec3(0.0)), vec3(0.94));
                outCol = smartHdrCurve(outCol);
                outCol = mix(outCol, smoothstep(0.0, 1.0, outCol), 0.16);
                outCol = applyVibrance(outCol, 0.14);
            } else if (filterId == 1) {
                // iPhone Bright Portrait (airy luminous skin, neutral crisp background)
                outCol = cleanIndoorWB(outCol, 1.0);
                outCol = pow(max(outCol, vec3(0.0)), vec3(0.89));
                outCol = smartHdrCurve(outCol);
                outCol = mix(outCol, smoothstep(0.0, 1.0, outCol), 0.12);
                outCol = applyVibrance(outCol, 0.12);
            } else if (filterId == 2) {
                // iPhone Rich Warm (Apple Photographic Style: clean natural golden warmth)
                outCol = cleanIndoorWB(outCol, 0.35);
                outCol = outCol * vec3(1.045, 1.01, 0.945);
                outCol = smartHdrCurve(outCol);
                outCol = mix(outCol, smoothstep(0.0, 1.0, outCol), 0.22);
                outCol = applyVibrance(outCol, 0.16);
            } else if (filterId == 3) {
                // iPhone Cool Crisp (kills all indoor yellow light, ultra clean studio tone)
                outCol = cleanIndoorWB(outCol, 1.35);
                outCol = pow(max(outCol, vec3(0.0)), vec3(0.95));
                outCol = mix(outCol, smoothstep(0.0, 1.0, outCol), 0.20);
                outCol = applyVibrance(outCol, 0.10);
            } else if (filterId == 4) {
                // iPhone Cinematic (clean filmic contrast without muddy orange/green tints)
                outCol = cleanIndoorWB(outCol, 0.70);
                outCol = outCol * 0.96 + 0.025;
                outCol = mix(outCol, smoothstep(0.0, 1.0, outCol), 0.28);
                outCol = applyVibrance(outCol, 0.08);
            } else if (filterId == 5) {
                // iPhone Silver Noir (clean Apple monochrome)
                float luma = dot(outCol, vec3(0.299, 0.587, 0.114));
                float bw = smoothstep(0.03, 0.97, luma);
                bw = pow(bw, 1.02);
                outCol = vec3(bw);
            }

            return clamp(outCol, 0.0, 1.0);
        }

        void main() {
            vec3 base = texture2D(uTexture, vTexCoord).rgb;
            vec3 refined = skinBeauty(vTexCoord, base, uBeauty);
            vec3 finalColor = applyIPhoneStyle(refined, uFilter);
            gl_FragColor = vec4(finalColor, 1.0);
        }
    """
}
