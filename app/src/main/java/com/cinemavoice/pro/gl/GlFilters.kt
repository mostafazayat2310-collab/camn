package com.cinemavoice.pro.gl

enum class CinematicFilter(val id: Int, val labelAr: String) {
    ORIGINAL(0, "أصلي"),
    TEAL_ORANGE(1, "تيل وأورنج"),
    KODAK_WARM(2, "كوداك 2383"),
    MATTE_FILM(3, "مات فيلم"),
    GOLDEN_HOUR(4, "الساعة الذهبية"),
    NOIR_BW(5, "نوار B&W"),
    CRISP_PUNCH(6, "واضح وحاد")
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
            // Apply horizontal mirror in screen/clip space BEFORE uTexMatrix
            // so front-camera mirroring is always left-right regardless of sensor rotation.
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

        vec3 skinBeauty(vec2 uv, vec3 baseColor, float strength) {
            if (strength <= 0.01) return baseColor;

            // Edge-preserving bilateral-like 9-tap blur
            vec3 sum = baseColor * 0.24;
            float weightSum = 0.24;

            vec2 offsets[8];
            offsets[0] = vec2(-2.2, 0.0);
            offsets[1] = vec2(2.2, 0.0);
            offsets[2] = vec2(0.0, -2.2);
            offsets[3] = vec2(0.0, 2.2);
            offsets[4] = vec2(-1.6, -1.6);
            offsets[5] = vec2(1.6, -1.6);
            offsets[6] = vec2(-1.6, 1.6);
            offsets[7] = vec2(1.6, 1.6);

            for (int i = 0; i < 8; i++) {
                vec3 sampleCol = texture2D(uTexture, uv + offsets[i] * uTexelSize).rgb;
                float diff = length(sampleCol - baseColor);
                // Keep eyes, brows, hair, and sharp edges untouched
                float w = exp(-(diff * diff) / 0.014) * 0.095;
                sum += sampleCol * w;
                weightSum += w;
            }
            vec3 smoothed = sum / weightSum;

            // Detect skin likelihood smoothly
            float skinMask = smoothstep(0.08, 0.25, baseColor.r - baseColor.b) *
                             smoothstep(0.02, 0.18, baseColor.r - baseColor.g);
            float blendAmt = strength * mix(0.22, 0.85, skinMask);

            vec3 result = mix(baseColor, smoothed, blendAmt);

            // Subtle natural brightness lift & warm healthy skin tone
            vec3 lifted = pow(max(result, vec3(0.001)), vec3(1.0 - strength * 0.10));
            lifted += vec3(0.018, 0.012, 0.004) * strength * skinMask;
            return clamp(lifted, 0.0, 1.0);
        }

        vec3 applyCinematic(vec3 col, int filterId, vec2 uv) {
            float luma = dot(col, vec3(0.299, 0.587, 0.114));
            vec3 outCol = col;

            if (filterId == 1) {
                // Teal & Orange Hollywood Split-Toning
                vec3 shadows = vec3(-0.04, 0.03, 0.09);
                vec3 highlights = vec3(0.09, 0.03, -0.05);
                outCol = col + mix(shadows, highlights, smoothstep(0.2, 0.8, luma));
                outCol = mix(outCol, smoothstep(0.0, 1.0, outCol), 0.35);
            } else if (filterId == 2) {
                // Kodak 2383 Warm Film
                outCol = vec3(col.r * 1.06 + 0.02, col.g * 1.02 + 0.01, col.b * 0.90 + 0.02);
                outCol = mix(outCol, outCol * outCol * (3.0 - 2.0 * outCol), 0.28);
            } else if (filterId == 3) {
                // Matte Moody Film (lifted blacks)
                outCol = col * 0.88 + 0.055;
                outCol = mix(vec3(luma * 0.9 + 0.05), outCol, 0.82);
            } else if (filterId == 4) {
                // Golden Hour
                outCol = col * vec3(1.10, 1.03, 0.88) + vec3(0.03, 0.015, -0.01);
                outCol = pow(max(outCol, vec3(0.0)), vec3(0.95));
            } else if (filterId == 5) {
                // Noir B&W
                float bw = smoothstep(0.04, 0.96, luma);
                bw = pow(bw, 1.08);
                outCol = vec3(bw);
            } else if (filterId == 6) {
                // Crisp Clean Punch
                outCol = mix(vec3(luma), col, 1.24);
                outCol = (outCol - 0.5) * 1.12 + 0.5;
            }

            // Subtle clean vignette on non-original filters
            if (filterId != 0) {
                vec2 centered = uv - 0.5;
                float vig = 1.0 - smoothstep(0.42, 0.92, dot(centered, centered) * 1.9);
                outCol *= mix(0.84, 1.0, vig);
            }

            return clamp(outCol, 0.0, 1.0);
        }

        void main() {
            vec3 base = texture2D(uTexture, vTexCoord).rgb;
            vec3 beautified = skinBeauty(vTexCoord, base, uBeauty);
            vec3 finalColor = applyCinematic(beautified, uFilter, vTexCoord);
            gl_FragColor = vec4(finalColor, 1.0);
        }
    """
}
