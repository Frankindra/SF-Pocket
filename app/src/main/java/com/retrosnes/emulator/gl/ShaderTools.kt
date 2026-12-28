package com.retrosnes.emulator.gl

import android.opengl.GLES20
import android.util.Log

import com.retrosnes.emulator.ui.AppLanguageManager

enum class ShaderType(private val displayNameEn: String, private val displayNameEs: String) {
    DEFAULT("Original", "Original"),
    DIORAMA_25D("Diorama 2.5D PK", "Diorama 2.5D PK"),
    SHARP_BILINEAR("Sharp Pixel (Quilez)", "Sharp Pixel (Quilez)"),
    CRT_SCANLINES("CRT Scanlines", "CRT Scanlines"),
    CRT_TRINITRON("CRT Trinitron (Curvature & Phosphor)", "CRT Trinitron (Curvatura & Fósforo)"),
    HQ2X("HQ2X Smooth", "HQ2X Suavizado"),
    LCD_GRID("LCD Grid", "LCD Retrícula"),
    LCD_DMG_GREEN("GB DMG-01 (Retro Green)", "GB DMG-01 (Verde Retro)");

    val displayName: String
        get() = AppLanguageManager.tr(displayNameEn, displayNameEs)
}

class ShaderProgram(
    val programId: Int,
    val aPositionHandle: Int,
    val aTexCoordHandle: Int,
    val uMVPMatrixHandle: Int,
    val uTextureHandle: Int,
    val uTextureSizeHandle: Int,
    val uBrightnessHandle: Int,
    val uContrastHandle: Int
)

object ShaderTools {
    private const val TAG = "ShaderTools"

    private const val VS_DEFAULT = """
        uniform mat4 u_MVPMatrix;
        attribute vec4 a_Position;
        attribute vec2 a_TexCoordinate;
        varying vec2 v_TexCoordinate;
        void main() {
            gl_Position = u_MVPMatrix * a_Position;
            v_TexCoordinate = a_TexCoordinate;
        }
    """

    private const val FS_DEFAULT = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform float u_Brightness;
        uniform float u_Contrast;
        void main() {
            vec4 color = texture2D(u_Texture, v_TexCoordinate);
            color.rgb = (color.rgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = color;
        }
    """

    // Quilez Sharp Bilinear filter (Preserves crisp pixels without edge distortion)
    private const val FS_QUILEZ = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;
        
        vec2 quilezFilter(vec2 uv) {
            vec2 p = uv * u_TextureSize - 0.5;
            vec2 i = floor(p);
            vec2 f = p - i;
            f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            return (i + f + 0.5) / u_TextureSize;
        }

        void main() {
            vec2 uv = quilezFilter(v_TexCoordinate);
            vec4 color = texture2D(u_Texture, uv);
            color.rgb = (color.rgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = color;
        }
    """

    // CRT Scanlines Shader
    private const val FS_SCANLINES = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;

        void main() {
            vec4 color = texture2D(u_Texture, v_TexCoordinate);
            float scanline = sin(v_TexCoordinate.y * u_TextureSize.y * 3.14159265) * 0.5 + 0.5;
            float factor = 0.85 + 0.15 * scanline;
            color.rgb *= factor;
            color.rgb = (color.rgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = color;
        }
    """

    // HQ2X Fast Shader
    private const val FS_HQ2X = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;

        void main() {
            vec2 dg1 = vec2(0.5 / u_TextureSize.x, 0.5 / u_TextureSize.y);
            vec4 c0 = texture2D(u_Texture, v_TexCoordinate);
            vec4 c1 = texture2D(u_Texture, v_TexCoordinate + vec2(-dg1.x, -dg1.y));
            vec4 c2 = texture2D(u_Texture, v_TexCoordinate + vec2( dg1.x, -dg1.y));
            vec4 c3 = texture2D(u_Texture, v_TexCoordinate + vec2(-dg1.x,  dg1.y));
            vec4 c4 = texture2D(u_Texture, v_TexCoordinate + vec2( dg1.x,  dg1.y));
            vec4 color = (c0 * 2.0 + c1 + c2 + c3 + c4) / 6.0;
            color.rgb = (color.rgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = color;
        }
    """

    // Authentic Retro LCD Matrix Shader (Cuadrícula bidireccional horizontal + vertical nítida de LCD)
    private const val FS_LCD = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;

        void main() {
            vec4 color = texture2D(u_Texture, v_TexCoordinate);

            // Rejilla de cristal líquido bidireccional de alta definición (píxeles reales de LCD)
            float gridH = sin(v_TexCoordinate.y * u_TextureSize.y * 3.1415926535) * 0.5 + 0.5;
            float gridV = sin(v_TexCoordinate.x * u_TextureSize.x * 3.1415926535) * 0.5 + 0.5;

            // Perfil de celda LCD: centro brillante y cuadrícula de matriz bien definida
            float cell = pow(gridH * gridV, 0.40);
            float lcdFactor = 0.70 + 0.30 * cell;

            color.rgb *= lcdFactor;
            color.rgb = (color.rgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = color;
        }
    """


    // Sony Trinitron CRT Shader: Authentic cylindrical barrel curvature, aperture grille RGB phosphor mask, scanlines and vignette
    private const val FS_CRT_TRINITRON = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;

        vec2 barrelCurvature(vec2 uv) {
            vec2 cc = uv - 0.5;
            float dist = dot(cc, cc);
            return uv + cc * (dist * 0.09);
        }

        void main() {
            vec2 uv = barrelCurvature(v_TexCoordinate);
            if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }

            vec4 color = texture2D(u_Texture, uv);

            // 1. Scanlines horizontales nítidas
            float scanline = sin(uv.y * u_TextureSize.y * 3.1415926535) * 0.5 + 0.5;
            float scanFactor = 0.80 + 0.20 * scanline;

            // 2. Máscara de fósforo RGB estilo Trinitron (Aperture Grille vertical)
            float subpixel = mod(floor(gl_FragCoord.x), 3.0);
            vec3 phosphorMask = vec3(0.82);
            if (subpixel < 1.0) {
                phosphorMask = vec3(1.18, 0.76, 0.76);
            } else if (subpixel < 2.0) {
                phosphorMask = vec3(0.76, 1.18, 0.76);
            } else {
                phosphorMask = vec3(0.76, 0.76, 1.18);
            }

            // 3. Viñeteado perimetral sutil de tubo de rayos catódicos
            float vig = 16.0 * uv.x * uv.y * (1.0 - uv.x) * (1.0 - uv.y);
            vig = clamp(pow(vig, 0.16), 0.0, 1.0);

            color.rgb *= scanFactor * phosphorMask * vig;
            color.rgb = (color.rgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = color;
        }
    """

    // Original Game Boy DMG-01 Olive Green Matrix LCD Shader (Paleta oficial 4 tonos + rejilla de píxeles)
    private const val FS_LCD_DMG = """
        precision mediump float;
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;

        void main() {
            vec4 color = texture2D(u_Texture, v_TexCoordinate);

            // Luminancia perceptual
            float lum = dot(color.rgb, vec3(0.299, 0.587, 0.114));

            // Paleta auténtica de 4 tonos verde oliva Game Boy DMG-01 de 1989
            vec3 dmgColor;
            if (lum > 0.72) {
                dmgColor = vec3(155.0 / 255.0, 188.0 / 255.0, 15.0 / 255.0); // #9BBC0F Más claro
            } else if (lum > 0.46) {
                dmgColor = vec3(139.0 / 255.0, 172.0 / 255.0, 15.0 / 255.0); // #8BAC0F Medio claro
            } else if (lum > 0.22) {
                dmgColor = vec3(48.0 / 255.0, 98.0 / 255.0, 48.0 / 255.0);    // #306230 Verde oscuro
            } else {
                dmgColor = vec3(15.0 / 255.0, 56.0 / 255.0, 15.0 / 255.0);    // #0F380F Negro DMG
            }

            // Separación de matriz de puntos (dot matrix grid)
            vec2 grid = fract(v_TexCoordinate * u_TextureSize);
            float gap = 0.07;
            if (grid.x < gap || grid.x > (1.0 - gap) || grid.y < gap || grid.y > (1.0 - gap)) {
                dmgColor *= 0.84;
            }

            dmgColor = (dmgColor - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = vec4(dmgColor, color.a);
        }
    """

    // Diorama 2.5D Shader for Pokémon (GB / GBC / GBA) — V8 Continuous Bijective 3D Relief Edition:
    // 1. Cero Doble Contorno / Cero Ghosting:
    //    - Reemplaza el raycast discreto por pasos en estructuras por un Predictor-Corrector Continuo
    //      Biyectivo de 2 etapas sobre un perfil de arco suavizado (distBase + distTop), haciendo
    //      matemáticamente imposible duplicar líneas horizontales o dejar copias fantasma en el suelo.
    // 2. Cero Bordes Arrancados en Muebles, Árboles o Piso:
    //    - getStructureElev no perfora el perímetro de contacto entre estructuras y suelo/sprites
    //      (solo bloquea interpolación con UI Alpha <= 0.28 mediante minA >= 0.405).
    // 3. Recorte Estricto al Tablero (if (!inBoard) antes de sprites y estructuras) y Presencia 3D Limpia:
    //    - Enderezado vertical de fachadas (dxDeskew), expansión de pared frontal + escorzo de techo,
    //      oclusión ambiental en la base, bisel especular en cornisa y relieve lateral 3D.
    private const val FS_DIORAMA_25D = """
        #ifdef GL_FRAGMENT_PRECISION_HIGH
        precision highp float;
        #else
        precision mediump float;
        #endif
        varying vec2 v_TexCoordinate;
        uniform sampler2D u_Texture;
        uniform vec2 u_TextureSize;
        uniform float u_Brightness;
        uniform float u_Contrast;

        vec2 exactTexel(vec2 uv) {
            return (floor(clamp(uv, 0.0, 1.0) * u_TextureSize) + 0.5) / u_TextureSize;
        }

        vec2 sharpPixelCoord(vec2 uv) {
            vec2 p = clamp(uv, 0.0, 1.0) * u_TextureSize - 0.5;
            vec2 i = floor(p);
            vec2 f = p - i;
            f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            return (i + f + 0.5) / u_TextureSize;
        }

        vec3 sampleEdgeSafeRgb(vec2 uv) {
            vec2 eUv = exactTexel(uv);
            vec4 eCol = texture2D(u_Texture, eUv);
            vec2 sUv = sharpPixelCoord(uv);
            vec4 sCol = texture2D(u_Texture, sUv);
            if (abs(sCol.a - eCol.a) <= 0.022) {
                return sCol.rgb;
            }
            return eCol.rgb;
        }

        // Escala Invertida Continua de Elevación 3D (168/255 = 0.659 -> 0.0 en bordes; 108/255 = 0.424 -> 1.0 en cresta/cornisa)
        // Sin corte abrupto en el perímetro de contacto con suelo (1.0) o sprites (>= 0.745): cuando GL_LINEAR mezcla
        // con suelo o sprite, a0 sube hacia >= 0.659 y se atenúa suavemente a 0.0 sin crear huecos ni arrancar contornos.
        // minA >= 0.405 bloquea al 100% cualquier interpolación con cajas de UI (Alpha = 50/255 = 0.196).
        float getStructureElev(vec2 uv) {
            vec2 tc = exactTexel(uv);
            vec2 dx = vec2(0.42 / u_TextureSize.x, 0.0);
            vec2 dy = vec2(0.0, 0.42 / u_TextureSize.y);
            float a0 = texture2D(u_Texture, tc).a;
            float aL = texture2D(u_Texture, tc - dx).a;
            float aR = texture2D(u_Texture, tc + dx).a;
            float aU = texture2D(u_Texture, tc - dy).a;
            float aD = texture2D(u_Texture, tc + dy).a;
            float minA = min(a0, min(min(aL, aR), min(aU, aD)));
            if (minA >= 0.405 && a0 <= 0.660) {
                return clamp((0.659 - a0) / 0.235, 0.0, 1.0);
            }
            return 0.0;
        }

        void main() {
            vec2 uv = v_TexCoordinate;
            vec2 halfTexel = vec2(0.5) / u_TextureSize;

            // 1. Tablero 3D con perspectiva de maqueta y rodillo C1 continuo en el horizonte
            float xCentered = uv.x - 0.5;
            float horizonArch = (xCentered * xCentered) * 0.022 * (1.0 - uv.y);

            float topMargin = 0.064 + horizonArch;
            float botMargin = 0.956 + horizonArch * 0.20;
            float vBoard = (uv.y - topMargin) / (botMargin - topMargin);

            float groundY = vBoard;
            if (vBoard >= 0.0 && vBoard < 0.16) {
                float tRoll = (0.16 - vBoard) / 0.16;
                groundY = vBoard * (1.0 - 0.14 * tRoll);
            }

            float vClamped = clamp(vBoard, 0.0, 1.0);
            float sideCurve = sin(vClamped * 3.14159265) * 0.010;
            float halfW = mix(0.415, 0.492, vClamped) + sideCurve;
            float groundX = xCentered / (halfW * 2.0) + 0.5;

            vec2 groundUv = vec2(groundX, groundY);
            bool inBoard = (groundX >= 0.0 && groundX <= 1.0 && groundY >= 0.0 && groundY <= 1.0);
            bool inFrontSlab = (groundX >= 0.0 && groundX <= 1.0 && vBoard > 1.0 && vBoard <= 1.036);

            // 2. Recorte Estricto al Tablero (ningún sprite o estructura puede salirse al margen negro)
            if (!inBoard) {
                if (inFrontSlab) {
                    vec2 edgeUv = clamp(vec2(groundX, 1.0 - halfTexel.y), halfTexel, 1.0 - halfTexel);
                    vec3 slabRgb = texture2D(u_Texture, exactTexel(edgeUv)).rgb * 0.36;
                    slabRgb = (slabRgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
                    gl_FragColor = vec4(clamp(slabRgb, 0.0, 1.0), 1.0);
                } else {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                }
                return;
            }

            vec2 clampedGroundUv = clamp(groundUv, halfTexel, 1.0 - halfTexel);
            float baseAlpha = texture2D(u_Texture, exactTexel(clampedGroundUv)).a;

            // 3. Cajas de Diálogo / Menú / Cartel de Zona ("CIUDAD AZULONA") (Alpha <= 0.28): planas y nítidas
            if (baseAlpha <= 0.28) {
                vec3 uiRgb = sampleEdgeSafeRgb(clampedGroundUv);
                uiRgb = (uiRgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
                gl_FragColor = vec4(clamp(uiRgb, 0.0, 1.0), 1.0);
                return;
            }

            // Atenuación suave de elevación en los bordes superior e inferior del tablero
            float borderTaper = smoothstep(0.0, 0.07, vClamped) * smoothstep(1.0, 0.94, vClamped);

            // 4. Sprites Billboard Invariantes (Alpha 0.72..0.975 -> 190..245):
            //    Renderizado directo y nítido en su anclaje sobre el tablero 3D con relieve cenital.
            //    Cero saltos de profundidad al caminar, cero huecos y cero interferencia entre sprites!
            bool hitSprite = (baseAlpha >= 0.72 && baseAlpha <= 0.975);
            float spriteHeight = hitSprite ? clamp((baseAlpha - 0.745) / 0.215, 0.0, 1.0) : 0.0;

            // 5. Extrusión 3D Biyectiva Continua para Edificios y Mostradores (Cero Ghosting / Cero Líneas Dobles):
            //    Usa Predictor-Corrector continuo de 2 etapas con enderezado lateral (Deskew 90°) sobre el
            //    campo de elevación en arco suavizado (0 en base frontal y borde trasero -> 1.0 en cornisa).
            bool hitStruct = false;
            vec2 structUv = clampedGroundUv;
            float structHeight = 0.0;
            float maxStructLift = 3.8;

            if (!hitSprite) {
                float h0 = getStructureElev(clampedGroundUv);
                vec2 off0 = vec2(
                    -xCentered * 0.25 * (h0 * maxStructLift * borderTaper / u_TextureSize.x),
                    (h0 * maxStructLift * borderTaper) / u_TextureSize.y
                );
                vec2 predUv = clamp(groundUv + off0, halfTexel, 1.0 - halfTexel);
                float h1 = getStructureElev(predUv);
                float hAvg = 0.45 * h0 + 0.55 * h1;
                if (hAvg > 0.012) {
                    vec2 off1 = vec2(
                        -xCentered * 0.25 * (hAvg * maxStructLift * borderTaper / u_TextureSize.x),
                        (hAvg * maxStructLift * borderTaper) / u_TextureSize.y
                    );
                    vec2 finalUv = clamp(groundUv + off1, halfTexel, 1.0 - halfTexel);
                    float h2 = getStructureElev(finalUv);
                    structHeight = 0.35 * hAvg + 0.65 * max(h1, h2);
                    if (structHeight > 0.012) {
                        hitStruct = true;
                        structUv = finalUv;
                    }
                }
            }

            vec3 sceneRgb;

            if (hitSprite) {
                sceneRgb = sampleEdgeSafeRgb(clampedGroundUv);
                sceneRgb *= (0.97 + 0.12 * spriteHeight);
            } else if (hitStruct) {
                // 6. Iluminación Volumétrica 3D de Edificios (Bisel de Cornisa + Paredes Laterales + Oclusión en Base)
                sceneRgb = sampleEdgeSafeRgb(structUv);
                float hCur = structHeight;
                float hUp  = getStructureElev(clamp(structUv - vec2(0.0, 1.0 / u_TextureSize.y), halfTexel, 1.0 - halfTexel));
                float hDn  = getStructureElev(clamp(structUv + vec2(0.0, 1.0 / u_TextureSize.y), halfTexel, 1.0 - halfTexel));
                float hL   = getStructureElev(clamp(structUv - vec2(1.0 / u_TextureSize.x, 0.0), halfTexel, 1.0 - halfTexel));
                float hR   = getStructureElev(clamp(structUv + vec2(1.0 / u_TextureSize.x, 0.0), halfTexel, 1.0 - halfTexel));

                // Luz especular en la arista de la cornisa (donde la pared frontal vertical se une al techo)
                float vBevel = clamp((hCur - hUp) * 0.14 - (hCur - hDn) * 0.10, -0.10, 0.13);
                // Sombreado volumétrico de paredes laterales izquierda/derecha
                float hBevel = clamp((hL - hR) * 0.09, -0.08, 0.08);
                // Oclusión ambiental en el cimiento y realce en la cresta 3D
                float reliefShade = mix(-0.04, 0.09, hCur);
                sceneRgb *= (1.0 + reliefShade + vBevel + hBevel);
            } else {
                // 7. Suelo caminable (Alpha >= 0.98)
                sceneRgb = sampleEdgeSafeRgb(clampedGroundUv);
            }

            // 9. Desenfoque Gaussiano 2D Real de 9 muestras solo en suelo lejano (excluye edificios y sprites)
            if (groundY < 0.20 && !hitSprite && !hitStruct) {
                float dofFactor = smoothstep(0.0, 0.20, 0.20 - groundY);
                vec2 rStep = vec2(dofFactor * 0.65) / u_TextureSize;

                vec3 g00 = texture2D(u_Texture, clampedGroundUv).rgb * 0.25;
                vec3 gL  = texture2D(u_Texture, clamp(clampedGroundUv + vec2(-rStep.x, 0.0), halfTexel, 1.0 - halfTexel)).rgb * 0.125;
                vec3 gR  = texture2D(u_Texture, clamp(clampedGroundUv + vec2( rStep.x, 0.0), halfTexel, 1.0 - halfTexel)).rgb * 0.125;
                vec3 gU  = texture2D(u_Texture, clamp(clampedGroundUv + vec2(0.0, -rStep.y), halfTexel, 1.0 - halfTexel)).rgb * 0.125;
                vec3 gD  = texture2D(u_Texture, clamp(clampedGroundUv + vec2(0.0,  rStep.y), halfTexel, 1.0 - halfTexel)).rgb * 0.125;
                vec3 gUL = texture2D(u_Texture, clamp(clampedGroundUv + vec2(-rStep.x, -rStep.y), halfTexel, 1.0 - halfTexel)).rgb * 0.0625;
                vec3 gUR = texture2D(u_Texture, clamp(clampedGroundUv + vec2( rStep.x, -rStep.y), halfTexel, 1.0 - halfTexel)).rgb * 0.0625;
                vec3 gDL = texture2D(u_Texture, clamp(clampedGroundUv + vec2(-rStep.x,  rStep.y), halfTexel, 1.0 - halfTexel)).rgb * 0.0625;
                vec3 gDR = texture2D(u_Texture, clamp(clampedGroundUv + vec2( rStep.x,  rStep.y), halfTexel, 1.0 - halfTexel)).rgb * 0.0625;

                vec3 gaussRgb = g00 + gL + gR + gU + gD + gUL + gUR + gDL + gDR;
                sceneRgb = mix(sceneRgb, gaussRgb, dofFactor * 0.62);
            }

            // 10. Iluminación cálida de maqueta y micro-saturación
            vec2 spotCenter = vec2(0.50, 0.54);
            float distToSpot = length((clampedGroundUv - spotCenter) * vec2(1.0, 1.15));
            float spotlight = 1.05 - smoothstep(0.15, 0.85, distToSpot) * 0.12;
            sceneRgb *= spotlight;

            float gray = dot(sceneRgb, vec3(0.2126, 0.7152, 0.0722));
            sceneRgb = mix(vec3(gray), sceneRgb, 1.13);
            sceneRgb *= vec3(1.02, 1.01, 0.98);

            sceneRgb = (sceneRgb - 0.5) * u_Contrast + 0.5 + u_Brightness;
            gl_FragColor = vec4(clamp(sceneRgb, 0.0, 1.0), 1.0);
        }
    """

    fun buildShader(type: ShaderType): ShaderProgram {
        val fsSource = when (type) {
            ShaderType.DEFAULT -> FS_DEFAULT
            ShaderType.DIORAMA_25D -> FS_DIORAMA_25D
            ShaderType.SHARP_BILINEAR -> FS_QUILEZ
            ShaderType.CRT_SCANLINES -> FS_SCANLINES
            ShaderType.CRT_TRINITRON -> FS_CRT_TRINITRON
            ShaderType.HQ2X -> FS_HQ2X
            ShaderType.LCD_GRID -> FS_LCD
            ShaderType.LCD_DMG_GREEN -> FS_LCD_DMG
        }

        val programId = createProgram(VS_DEFAULT, fsSource)
        return ShaderProgram(
            programId = programId,
            aPositionHandle = GLES20.glGetAttribLocation(programId, "a_Position"),
            aTexCoordHandle = GLES20.glGetAttribLocation(programId, "a_TexCoordinate"),
            uMVPMatrixHandle = GLES20.glGetUniformLocation(programId, "u_MVPMatrix"),
            uTextureHandle = GLES20.glGetUniformLocation(programId, "u_Texture"),
            uTextureSizeHandle = GLES20.glGetUniformLocation(programId, "u_TextureSize"),
            uBrightnessHandle = GLES20.glGetUniformLocation(programId, "u_Brightness"),
            uContrastHandle = GLES20.glGetUniformLocation(programId, "u_Contrast")
        )
    }

    private fun loadShader(type: Int, shaderCode: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, shaderCode)
        GLES20.glCompileShader(shader)
        val compileStatus = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            Log.e(TAG, "Shader compilation error: $log")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program linking error: " + GLES20.glGetProgramInfoLog(program))
            GLES20.glDeleteProgram(program)
            return 0
        }
        return program
    }
}
