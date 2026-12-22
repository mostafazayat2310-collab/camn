package com.cinemavoice.pro.gl

enum class CinematicFilter(val id: Int, val labelAr: String) {
    STUDIO_CLEAN(0, "استوديو نقي"),
    NATURAL_WARM(1, "دافئ طبيعي"),
    CINEMA_SOFT(2, "سينما هادئ"),
    ORIGINAL(3, "أصلي")
}

object GlFilters {
    const val VERTEX_SHADER = """
        attribute vec4 aPosition;
        attribute vec4 aTexCoord;
        uniform mat4 uTexMatrix;
        uniform float uMirrorX;
        uniform vec2 uCropScale;
        varying vec2 vTexCoord;
        varying vec2 vScreenUv;
        void main() {
            vec4 pos = aPosition;
            pos.x = mix(pos.x, -pos.x, uMirrorX);
            pos.xy *= uCropScale;
            gl_Position = pos;
            vTexCoord = (uTexMatrix * aTexCoord).xy;
            // Upright screen UV for sampling ML Kit portrait mask
            vScreenUv = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
        }
    """

    const val FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;

        uniform samplerExternalOES uTexture;
        uniform sampler2D uPortraitMask;
        uniform float uPortraitEnabled;
        uniform float uBeauty;
        uniform int uFilter;
        uniform vec2 uTexelSize;

        varying vec2 vTexCoord;
        varying vec2 vScreenUv;

        // Clean background bokeh blur (only evaluated when Portrait Video is ON)
        vec3 bokehBlur(vec2 uv) {
            vec3 acc = vec3(0.0);
            float stepR = 5.5;
            acc += texture2D(uTexture, uv).rgb * 0.16;
            acc += texture2D(uTexture, uv + vec2(-stepR, 0.0) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2( stepR, 0.0) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2(0.0, -stepR) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2(0.0,  stepR) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2(-stepR * 0.85, -stepR * 0.85) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2( stepR * 0.85, -stepR * 0.85) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2(-stepR * 0.85,  stepR * 0.85) * uTexelSize).rgb * 0.105;
            acc += texture2D(uTexture, uv + vec2( stepR * 0.85,  stepR * 0.85) * uTexelSize).rgb * 0.105;
            // Secondary wide ring for creamy DSLR depth
            float stepR2 = 11.0;
            acc += texture2D(uTexture, uv + vec2(-stepR2, 0.0) * uTexelSize).rgb * 0.04;
            acc += texture2D(uTexture, uv + vec2( stepR2, 0.0) * uTexelSize).rgb * 0.04;
            acc += texture2D(uTexture, uv + vec2(0.0, -stepR2) * uTexelSize).rgb * 0.04;
            acc += texture2D(uTexture, uv + vec2(0.0,  stepR2) * uTexelSize).rgb * 0.04;
            return acc / 1.16;
        }

        // Gentle texture-preserving skin refinement
        vec3 skinBeauty(vec2 uv, vec3 baseColor, float strength) {
            if (strength <= 0.01) return baseColor;
            vec3 sum = baseColor * 0.34;
            float wSum = 0.34;
            vec2 off[4];
            off[0] = vec2(-1.6, 0.0);
            off[1] = vec2( 1.6, 0.0);
            off[2] = vec2(0.0, -1.6);
            off[3] = vec2(0.0,  1.6);
            for (int i = 0; i < 4; i++) {
                vec3 sc = texture2D(uTexture, uv + off[i] * uTexelSize).rgb;
                float diff = length(sc - baseColor);
                float w = exp(-(diff * diff) / 0.010) * 0.165;
                sum += sc * w;
                wSum += w;
            }
            vec3 sm = sum / wSum;
            float skinMask = smoothstep(0.07, 0.24, baseColor.r - baseColor.b) *
                             smoothstep(0.015, 0.16, baseColor.r - baseColor.g);
            return clamp(mix(baseColor, sm, strength * mix(0.08, 0.58, skinMask)), 0.0, 1.0);
        }

        vec3 vibrance(vec3 c, float amt) {
            float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
            float sat = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
            return clamp(mix(vec3(l), c, 1.0 + amt * (1.0 - sat)), 0.0, 1.0);
        }

        // 4 Clean Studio-Grade Looks (Zero muddy tints, Zero oversaturation)
        vec3 studioGrade(vec3 c, int id) {
            if (id == 3) return c; // Original

            if (id == 0) {
                // Studio Clean: neutral white balance, crisp studio key-light lift, balanced contrast
                vec3 col = c * vec3(0.985, 0.99, 1.045);
                col = pow(max(col, vec3(0.0)), vec3(0.93));
                col = mix(col, smoothstep(0.0, 1.0, col), 0.14);
                return vibrance(col, 0.12);
            } else if (id == 1) {
                // Natural Warm: rich clean golden skin tone, zero orange cast
                vec3 col = c * vec3(1.035, 1.01, 0.955);
                col = pow(max(col, vec3(0.0)), vec3(0.94));
                col = mix(col, smoothstep(0.0, 1.0, col), 0.18);
                return vibrance(col, 0.14);
            } else {
                // Cinema Soft: silky editorial contrast, neutral-cool deep shadows
                vec3 col = c * vec3(0.97, 0.99, 1.03);
                float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
                col += mix(vec3(-0.02, 0.00, 0.03), vec3(0.02, 0.01, -0.01), l);
                col = col * 0.96 + 0.025;
                col = mix(col, smoothstep(0.0, 1.0, col), 0.24);
                return vibrance(col, 0.08);
            }
        }

        void main() {
            vec3 sharp = texture2D(uTexture, vTexCoord).rgb;
            vec3 fg = skinBeauty(vTexCoord, sharp, uBeauty);

            vec3 composed = fg;
            if (uPortraitEnabled > 0.5) {
                float mask = texture2D(uPortraitMask, vScreenUv).r;
                vec3 bg = bokehBlur(vTexCoord);
                composed = mix(bg, fg, mask);
            }

            gl_FragColor = vec4(studioGrade(composed, uFilter), 1.0);
        }
    """
}
