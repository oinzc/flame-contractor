/**
 * Flame Contractor — Pure WebGL Optical Water Surface (Grid-Free)
 * Combines:
 *  1) Real-time GPU 2D wave-equation heightfield simulation (Ping-Pong FBO, 8-tap isotropic Laplacian)
 *  2) Slow organic liquid caustics, stained-glass amber/sapphire light refraction & specular sheen
 */

export interface HeroWaterHandle {
  mode: 'half-float' | 'packed-rgba8'
  setTheme(isLight: boolean): void
  drop(nx: number, ny: number, strength?: number): void
  pause(): void
  resume(): void
}

interface RenderTarget {
  tex: WebGLTexture
  fbo: WebGLFramebuffer
}

interface PendingDrop {
  fromX: number
  fromY: number
  toX: number
  toY: number
  radius: number
  strength: number
}

export interface HeroWaterOptions {
  startPaused?: boolean
}

export function initHeroWater(options: HeroWaterOptions = {}): HeroWaterHandle | null {
  const hero = document.querySelector<HTMLElement>('.hero')
  const canvas = document.getElementById('hero-water') as HTMLCanvasElement | null
  if (!hero || !canvas) return null

  const gl =
    canvas.getContext('webgl2', {
      alpha: false,
      antialias: false,
      depth: false,
      stencil: false,
      preserveDrawingBuffer: true,
      powerPreference: 'default',
    }) ||
    canvas.getContext('webgl', {
      alpha: false,
      antialias: false,
      depth: false,
      stencil: false,
      preserveDrawingBuffer: true,
      powerPreference: 'default',
    })

  if (!gl) return null

  const isWebGL2 =
    typeof WebGL2RenderingContext !== 'undefined' && gl instanceof WebGL2RenderingContext
  const SIM_RES = 256
  const STEP_MS = 1000 / 60
  const STEP_SECONDS = STEP_MS / 1000

  function createTarget(
    internalFormat: number,
    format: number,
    type: number,
    filter: number,
  ): RenderTarget | null {
    if (!gl) return null
    while (!gl.isContextLost() && gl.getError() !== gl.NO_ERROR) {
      // drain prior GL errors
    }
    if (gl.isContextLost()) return null
    const tex = gl.createTexture()
    if (!tex) return null
    gl.bindTexture(gl.TEXTURE_2D, tex)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)

    if (type === gl.UNSIGNED_BYTE) {
      const initData = new Uint8Array(SIM_RES * SIM_RES * 4)
      for (let i = 0; i < initData.length; i += 4) {
        initData[i] = 128
        initData[i + 1] = 0
        initData[i + 2] = 128
        initData[i + 3] = 0
      }
      gl.texImage2D(gl.TEXTURE_2D, 0, internalFormat, SIM_RES, SIM_RES, 0, format, type, initData)
    } else {
      gl.texImage2D(gl.TEXTURE_2D, 0, internalFormat, SIM_RES, SIM_RES, 0, format, type, null)
    }

    const fbo = gl.createFramebuffer()
    if (!fbo) {
      gl.deleteTexture(tex)
      return null
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo)
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0)
    const status = gl.checkFramebufferStatus(gl.FRAMEBUFFER)
    const err = gl.getError()
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)

    if (status !== gl.FRAMEBUFFER_COMPLETE || err !== gl.NO_ERROR) {
      gl.deleteFramebuffer(fbo)
      gl.deleteTexture(tex)
      return null
    }
    return { tex, fbo }
  }

  function destroyTarget(t: RenderTarget | null): void {
    if (!t || !gl) return
    gl.deleteFramebuffer(t.fbo)
    gl.deleteTexture(t.tex)
  }

  let useHalfFloat = false
  let ping: RenderTarget | null = null
  let pong: RenderTarget | null = null

  function createTargets(): boolean {
    if (!gl || gl.isContextLost()) return false
    useHalfFloat = false
    if (isWebGL2) {
      const extColorFloat = gl.getExtension('EXT_color_buffer_float')
      const extColorHalf = gl.getExtension('EXT_color_buffer_half_float')
      gl.getExtension('OES_texture_half_float_linear')
      if (extColorFloat || extColorHalf) {
        const p1 = createTarget((gl as WebGL2RenderingContext).RGBA16F, gl.RGBA, (gl as WebGL2RenderingContext).HALF_FLOAT, gl.LINEAR)
        const p2 = p1
          ? createTarget((gl as WebGL2RenderingContext).RGBA16F, gl.RGBA, (gl as WebGL2RenderingContext).HALF_FLOAT, gl.LINEAR)
          : null
        if (p1 && p2) {
          useHalfFloat = true
          ping = p1
          pong = p2
        } else {
          destroyTarget(p1)
          destroyTarget(p2)
        }
      }
    } else {
      const extHalf = gl.getExtension('OES_texture_half_float')
      const extHalfLinear = gl.getExtension('OES_texture_half_float_linear')
      const extColorHalf = gl.getExtension('EXT_color_buffer_half_float')
      if (extHalf && extHalfLinear && extColorHalf) {
        const p1 = createTarget(gl.RGBA, gl.RGBA, extHalf.HALF_FLOAT_OES, gl.LINEAR)
        const p2 = p1 ? createTarget(gl.RGBA, gl.RGBA, extHalf.HALF_FLOAT_OES, gl.LINEAR) : null
        if (p1 && p2) {
          useHalfFloat = true
          ping = p1
          pong = p2
        } else {
          destroyTarget(p1)
          destroyTarget(p2)
        }
      }
    }

    if (!useHalfFloat) {
      ping = createTarget(gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, gl.NEAREST)
      pong = createTarget(gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, gl.NEAREST)
      if (!ping || !pong) {
        destroyTarget(ping)
        destroyTarget(pong)
        return false
      }
    }
    return true
  }

  if (!createTargets()) return null

  const PACK_GLSL = (halfFloat: boolean) => halfFloat
    ? `
      vec2 decodeState(vec4 c) { return c.rg; }
      vec4 encodeState(float h, float v) { return vec4(h, v, 0.0, 1.0); }
      float sampleHeightBilinear(sampler2D tex, vec2 uv, vec2 texel) {
        return texture2D(tex, clamp(uv, texel, 1.0 - texel)).r;
      }
    `
    : `
      float decode16(vec2 b) {
        float hi = floor(b.x * 255.0 + 0.5);
        float lo = floor(b.y * 255.0 + 0.5);
        float u = (hi * 256.0 + lo) / 65535.0;
        return (u - 0.5) * 4.0;
      }
      vec2 encode16(float x) {
        float u = clamp(x * 0.25 + 0.5, 0.0, 1.0);
        float scaled = floor(u * 65535.0 + 0.5);
        float hi = floor(scaled / 256.0) / 255.0;
        float lo = mod(scaled, 256.0) / 255.0;
        return vec2(hi, lo);
      }
      vec2 decodeState(vec4 c) { return vec2(decode16(c.rg), decode16(c.ba)); }
      vec4 encodeState(float h, float v) { return vec4(encode16(h), encode16(v)); }
      float sampleHeightBilinear(sampler2D tex, vec2 uv, vec2 texel) {
        vec2 clamped = clamp(uv, texel, 1.0 - texel);
        vec2 coord = clamped / texel - 0.5;
        vec2 f = fract(coord);
        vec2 base = (floor(coord) + 0.5) * texel;
        float h00 = decode16(texture2D(tex, base).rg);
        float h10 = decode16(texture2D(tex, base + vec2(texel.x, 0.0)).rg);
        float h01 = decode16(texture2D(tex, base + vec2(0.0, texel.y)).rg);
        float h11 = decode16(texture2D(tex, base + texel).rg);
        return mix(mix(h00, h10, f.x), mix(h01, h11, f.x), f.y);
      }
    `

  const VERT_SRC = `
    attribute vec2 a_pos;
    varying vec2 v_uv;
    void main() {
      v_uv = a_pos * 0.5 + 0.5;
      gl_Position = vec4(a_pos, 0.0, 1.0);
    }
  `

  const DROP_FRAG = (pack: string) => `
    precision highp float;
    uniform sampler2D u_state;
    uniform vec2 u_from;
    uniform vec2 u_to;
    uniform float u_radius;
    uniform float u_strength;
    uniform float u_aspect;
    varying vec2 v_uv;
    ${pack}

    float distToSegment(vec2 p, vec2 a, vec2 b) {
      vec2 pa = p - a;
      vec2 ba = b - a;
      float denom = dot(ba, ba);
      float t = denom > 1e-6 ? clamp(dot(pa, ba) / denom, 0.0, 1.0) : 0.0;
      return length(pa - ba * t);
    }

    void main() {
      vec2 st = decodeState(texture2D(u_state, v_uv));
      vec2 p = vec2(v_uv.x * u_aspect, v_uv.y);
      vec2 a = vec2(u_from.x * u_aspect, u_from.y);
      vec2 b = vec2(u_to.x * u_aspect, u_to.y);
      float d = distToSegment(p, a, b);
      float drop = max(0.0, 1.0 - d / u_radius);
      drop = 0.5 - 0.5 * cos(drop * 3.14159265);
      st.x = clamp(st.x + drop * u_strength, -1.6, 1.6);
      gl_FragColor = encodeState(st.x, st.y);
    }
  `

  const SIM_FRAG = (pack: string) => `
    precision highp float;
    uniform sampler2D u_state;
    uniform vec2 u_texel;
    uniform float u_damping;
    varying vec2 v_uv;
    ${pack}

    float readH(vec2 uv) {
      return decodeState(texture2D(u_state, clamp(uv, u_texel, 1.0 - u_texel))).x;
    }

    void main() {
      vec2 st = decodeState(texture2D(u_state, v_uv));
      float h = st.x;
      float v = st.y;

      vec2 dx = vec2(u_texel.x, 0.0);
      vec2 dy = vec2(0.0, u_texel.y);

      float avg =
        (readH(v_uv - dx) + readH(v_uv + dx) + readH(v_uv - dy) + readH(v_uv + dy)) * 0.2 +
        (readH(v_uv - dx - dy) + readH(v_uv + dx - dy) + readH(v_uv - dx + dy) + readH(v_uv + dx + dy)) * 0.05;

      v += (avg - h) * 1.42;
      v *= u_damping;
      h += v;

      float edge = min(min(v_uv.x, 1.0 - v_uv.x), min(v_uv.y, 1.0 - v_uv.y));
      float edgeFade = smoothstep(0.0, 0.045, edge);
      h *= mix(0.92, 1.0, edgeFade);
      v *= mix(0.92, 1.0, edgeFade);

      gl_FragColor = encodeState(clamp(h, -1.6, 1.6), clamp(v, -1.6, 1.6));
    }
  `

  const RENDER_FRAG = (pack: string) => `
    precision highp float;
    uniform sampler2D u_state;
    uniform vec2 u_texel;
    uniform vec2 u_resolution;
    uniform float u_time;
    uniform float u_theme;
    uniform float u_reduce;
    uniform vec2 u_pointer;
    uniform float u_pointerAct;
    varying vec2 v_uv;
    ${pack}

    float readH(vec2 uv) {
      return sampleHeightBilinear(u_state, uv, u_texel);
    }

    float organicWave(vec2 p, float t) {
      float w = 0.0;
      vec2 q = p;
      q += 0.28 * vec2(sin(p.y * 2.1 + t * 0.42), cos(p.x * 1.9 - t * 0.36));
      w += sin(q.x * 3.2 + q.y * 1.7 + t * 0.55) * 0.48;
      w += sin(q.x * -2.3 + q.y * 3.6 - t * 0.44) * 0.34;
      w += cos((q.x + q.y) * 5.1 + t * 0.68) * 0.18;
      return w;
    }

    vec3 sampleUnderwater(vec2 uv, float aspect, float t, float lightMode) {
      vec2 p = vec2((uv.x - 0.5) * aspect, uv.y - 0.5);

      vec2 wp = p;
      wp.x += sin(p.y * 2.6 + t * 0.22) * 0.14 + cos(p.x * 1.8 - t * 0.17) * 0.09;
      wp.y += cos(p.x * 2.4 - t * 0.2) * 0.12 + sin(p.y * 2.1 + t * 0.15) * 0.08;

      float emberPool = exp(-dot(wp - vec2(0.30, 0.06), wp - vec2(0.30, 0.06)) * 2.2);
      float emberCenter = exp(-dot(wp - vec2(-0.04, -0.02), wp - vec2(-0.04, -0.02)) * 2.1);
      float amberRibbon = exp(-pow(wp.y - 0.18 * sin(wp.x * 2.5 + t * 0.24) + 0.08, 2.0) * 14.0);
      float sapphirePool = exp(-dot(wp - vec2(-0.40, 0.20), wp - vec2(-0.40, 0.20)) * 2.4);
      float rosePool = exp(-dot(wp - vec2(-0.22, -0.28), wp - vec2(-0.22, -0.28)) * 2.4);
      float causticFold = 0.5 + 0.5 * sin(wp.x * 5.2 + sin(wp.y * 4.4 - t * 0.32) * 1.6 + t * 0.26);
      causticFold = pow(causticFold, 3.0);
      float causticFold2 = pow(0.5 + 0.5 * cos(wp.y * 4.6 - sin(wp.x * 3.8 + t * 0.24) * 1.4 - t * 0.21), 3.0);

      vec3 darkBase = mix(vec3(0.047, 0.051, 0.060), vec3(0.078, 0.088, 0.114), clamp(uv.y * 0.8 + uv.x * 0.25, 0.0, 1.0));
      darkBase += vec3(0.92, 0.38, 0.07) * (emberPool * 0.22 + amberRibbon * 0.105);
      darkBase += vec3(0.22, 0.46, 0.78) * (sapphirePool * 0.19 + causticFold * 0.05);
      darkBase += vec3(0.32, 0.50, 0.76) * (causticFold2 * 0.045);
      darkBase += vec3(1.00, 0.62, 0.30) * (causticFold * emberPool * 0.09);

      vec3 lightBase = mix(vec3(0.972, 0.952, 0.930), vec3(0.898, 0.936, 0.982), clamp(uv.y * 0.56 + (1.0 - uv.x) * 0.44, 0.0, 1.0));
      lightBase = mix(lightBase, vec3(0.996, 0.858, 0.735), clamp(emberPool * 0.52 + emberCenter * 0.46 + amberRibbon * 0.34, 0.0, 0.74));
      lightBase = mix(lightBase, vec3(0.790, 0.892, 0.992), clamp(sapphirePool * 0.64, 0.0, 0.66));
      lightBase = mix(lightBase, vec3(0.985, 0.882, 0.848), clamp(rosePool * 0.40, 0.0, 0.40));
      lightBase = mix(lightBase, vec3(0.998, 0.982, 0.956), causticFold * 0.34);
      lightBase = mix(lightBase, vec3(0.835, 0.896, 0.966), causticFold2 * 0.24);

      return mix(darkBase, lightBase, lightMode);
    }

    void main() {
      float aspect = u_resolution.x / max(1.0, u_resolution.y);
      float t = u_reduce > 0.5 ? 0.0 : u_time;

      float hC = readH(v_uv);
      float hL = readH(v_uv - vec2(u_texel.x, 0.0));
      float hR = readH(v_uv + vec2(u_texel.x, 0.0));
      float hD = readH(v_uv - vec2(0.0, u_texel.y));
      float hU = readH(v_uv + vec2(0.0, u_texel.y));

      vec2 physGrad = vec2(hR - hL, hU - hD);
      float laplacian = (hL + hR + hD + hU) - 4.0 * hC;

      vec2 wp = vec2(v_uv.x * aspect, v_uv.y) * 1.45;
      float eps = 0.025;
      float w0 = organicWave(wp, t);
      vec2 ambientGrad = vec2(
        organicWave(wp + vec2(eps, 0.0), t) - w0,
        organicWave(wp + vec2(0.0, eps), t) - w0
      ) * (u_reduce > 0.5 ? 0.015 : 0.055);

      vec2 slope = physGrad * 1.45 + ambientGrad;
      vec3 normal = normalize(vec3(-slope.x * 2.2, -slope.y * 2.2, 1.0));

      vec2 refractBase = normal.xy * 0.044;
      vec2 uvR = v_uv + refractBase * 1.12;
      vec2 uvG = v_uv + refractBase * 1.00;
      vec2 uvB = v_uv + refractBase * 0.88;

      float r = sampleUnderwater(uvR, aspect, t, u_theme).r;
      float g = sampleUnderwater(uvG, aspect, t, u_theme).g;
      float b = sampleUnderwater(uvB, aspect, t, u_theme).b;
      vec3 col = vec3(r, g, b);

      vec3 viewDir = vec3(0.0, 0.0, 1.0);
      vec3 lightWarm = normalize(vec3(0.55, 0.48, 0.85));
      vec3 lightCool = normalize(vec3(-0.65, 0.42, 0.82));

      float specWarm = pow(max(dot(normal, normalize(lightWarm + viewDir)), 0.0), 40.0);
      float specCool = pow(max(dot(normal, normalize(lightCool + viewDir)), 0.0), 52.0);

      float rippleEnergy = clamp(length(physGrad) * 4.8, 0.0, 1.0);
      float caustic = clamp(-laplacian * 3.0, 0.0, 1.0);

      vec2 ptrDelta = vec2((v_uv.x - u_pointer.x) * aspect, v_uv.y - u_pointer.y);
      float ptrGlow = exp(-dot(ptrDelta, ptrDelta) * 8.5) * u_pointerAct;
      vec3 ptrLight = normalize(vec3(-ptrDelta.x * 2.4, -ptrDelta.y * 2.4, 0.72));
      float specPtr = pow(max(dot(normal, normalize(ptrLight + viewDir)), 0.0), 26.0) * ptrGlow;

      if (u_theme < 0.5) {
        col += vec3(1.00, 0.68, 0.38) * (specWarm * 0.30 * (0.35 + rippleEnergy * 1.45));
        col += vec3(0.68, 0.84, 1.00) * (specCool * 0.18 * (0.25 + rippleEnergy * 1.35));
        col += vec3(1.00, 0.78, 0.54) * (caustic * 0.24 + specPtr * 0.38);
        col += vec3(0.98, 0.52, 0.18) * (ptrGlow * 0.068);
      } else {
        float trough = clamp(laplacian * 2.6, 0.0, 1.0);
        col = mix(col, vec3(0.72, 0.79, 0.90), trough * 0.38);
        col = mix(col, vec3(0.99, 0.66, 0.40), caustic * 0.40);
        col = mix(col, vec3(0.66, 0.84, 1.00), specCool * 0.32 * (0.25 + rippleEnergy * 1.25));
        col = mix(col, vec3(1.00, 0.996, 0.988), clamp(specWarm * 0.64 * (0.28 + rippleEnergy * 1.45) + specPtr * 0.56, 0.0, 0.80));
        col = mix(col, vec3(1.00, 0.84, 0.68), ptrGlow * 0.26);
      }

      vec3 canvasBg = mix(vec3(0.0588, 0.0627, 0.0706), vec3(0.9843, 0.9804, 0.9725), u_theme);
      float bottomFade = smoothstep(0.0, 0.22, v_uv.y);
      col = mix(canvasBg, col, bottomFade);

      gl_FragColor = vec4(col, 1.0);
    }
  `

  function compile(type: number, src: string): WebGLShader | null {
    if (!gl) return null
    const sh = gl.createShader(type)
    if (!sh) return null
    gl.shaderSource(sh, src)
    gl.compileShader(sh)
    if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) {
      console.warn('HeroWater shader error:', gl.getShaderInfoLog(sh))
      gl.deleteShader(sh)
      return null
    }
    return sh
  }

  function link(vsSrc: string, fsSrc: string): WebGLProgram | null {
    if (!gl) return null
    const vs = compile(gl.VERTEX_SHADER, vsSrc)
    const fs = compile(gl.FRAGMENT_SHADER, fsSrc)
    if (!vs || !fs) return null
    const prog = gl.createProgram()
    if (!prog) return null
    gl.attachShader(prog, vs)
    gl.attachShader(prog, fs)
    gl.linkProgram(prog)
    gl.deleteShader(vs)
    gl.deleteShader(fs)
    if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) {
      console.warn('HeroWater link error:', gl.getProgramInfoLog(prog))
      gl.deleteProgram(prog)
      return null
    }
    return prog
  }

  function createPrograms() {
    if (!gl || gl.isContextLost()) return null
    const pack = PACK_GLSL(useHalfFloat)
    const dropProg = link(VERT_SRC, DROP_FRAG(pack))
    const simProg = link(VERT_SRC, SIM_FRAG(pack))
    const renderProg = link(VERT_SRC, RENDER_FRAG(pack))
    if (!dropProg || !simProg || !renderProg) {
      destroyTarget(ping)
      destroyTarget(pong)
      return null
    }

    const quadBuf = gl.createBuffer()
    gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf)
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW)

    const dropLoc = {
      pos: gl.getAttribLocation(dropProg, 'a_pos'),
      state: gl.getUniformLocation(dropProg, 'u_state'),
      from: gl.getUniformLocation(dropProg, 'u_from'),
      to: gl.getUniformLocation(dropProg, 'u_to'),
      radius: gl.getUniformLocation(dropProg, 'u_radius'),
      strength: gl.getUniformLocation(dropProg, 'u_strength'),
      aspect: gl.getUniformLocation(dropProg, 'u_aspect'),
    }
    const simLoc = {
      pos: gl.getAttribLocation(simProg, 'a_pos'),
      state: gl.getUniformLocation(simProg, 'u_state'),
      texel: gl.getUniformLocation(simProg, 'u_texel'),
      damping: gl.getUniformLocation(simProg, 'u_damping'),
    }
    const renderLoc = {
      pos: gl.getAttribLocation(renderProg, 'a_pos'),
      state: gl.getUniformLocation(renderProg, 'u_state'),
      texel: gl.getUniformLocation(renderProg, 'u_texel'),
      resolution: gl.getUniformLocation(renderProg, 'u_resolution'),
      time: gl.getUniformLocation(renderProg, 'u_time'),
      theme: gl.getUniformLocation(renderProg, 'u_theme'),
      reduce: gl.getUniformLocation(renderProg, 'u_reduce'),
      pointer: gl.getUniformLocation(renderProg, 'u_pointer'),
      pointerAct: gl.getUniformLocation(renderProg, 'u_pointerAct'),
    }
    return { dropProg, simProg, renderProg, quadBuf, dropLoc, simLoc, renderLoc }
  }

  let programs = createPrograms()
  if (!programs) return null

  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)')
  let width = 1
  let height = 1
  let aspect = 1.6
  let visible = true
  let paused = Boolean(options.startPaused)
  let rafId = 0
  let sceneTime = 0
  let lastTs: number | null = null
  let stepBudgetMs = 0
  let nextAmbientDrop = 1.6
  let targetTheme = document.documentElement.dataset.theme === 'light' ? 1 : 0
  let currentTheme = targetTheme

  const pointer = { x: 0.5, y: 0.5, active: false, strength: 0, hasPrev: false, prevX: 0.5, prevY: 0.5 }
  const pendingDrops: PendingDrop[] = []

  function bindQuad(loc: number): void {
    if (!gl || !programs) return
    gl.bindBuffer(gl.ARRAY_BUFFER, programs.quadBuf)
    gl.enableVertexAttribArray(loc)
    gl.vertexAttribPointer(loc, 2, gl.FLOAT, false, 0, 0)
  }

  function swap(): void {
    const tmp = ping
    ping = pong
    pong = tmp
  }

  function applyDrop(fromX: number, fromY: number, toX: number, toY: number, radius: number, strength: number): void {
    if (!gl || !ping || !pong || !programs) return
    gl.viewport(0, 0, SIM_RES, SIM_RES)
    gl.bindFramebuffer(gl.FRAMEBUFFER, pong.fbo)
    const { dropProg, dropLoc } = programs
    gl.useProgram(dropProg)
    bindQuad(dropLoc.pos)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, ping.tex)
    gl.uniform1i(dropLoc.state, 0)
    gl.uniform2f(dropLoc.from, fromX, fromY)
    gl.uniform2f(dropLoc.to, toX, toY)
    gl.uniform1f(dropLoc.radius, radius)
    gl.uniform1f(dropLoc.strength, strength)
    gl.uniform1f(dropLoc.aspect, aspect)
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    swap()
  }

  function stepSim(): void {
    if (!gl || !ping || !pong || !programs) return
    gl.viewport(0, 0, SIM_RES, SIM_RES)
    gl.bindFramebuffer(gl.FRAMEBUFFER, pong.fbo)
    const { simProg, simLoc } = programs
    gl.useProgram(simProg)
    bindQuad(simLoc.pos)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, ping.tex)
    gl.uniform1i(simLoc.state, 0)
    gl.uniform2f(simLoc.texel, 1 / SIM_RES, 1 / SIM_RES)
    gl.uniform1f(simLoc.damping, 0.982)
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    swap()
  }

  function renderFrame(): void {
    if (!gl || !canvas || !ping || !programs) return
    gl.viewport(0, 0, canvas.width, canvas.height)
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    const { renderProg, renderLoc } = programs
    gl.useProgram(renderProg)
    bindQuad(renderLoc.pos)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, ping.tex)
    gl.uniform1i(renderLoc.state, 0)
    gl.uniform2f(renderLoc.texel, 1 / SIM_RES, 1 / SIM_RES)
    gl.uniform2f(renderLoc.resolution, width, height)
    gl.uniform1f(renderLoc.time, sceneTime)
    gl.uniform1f(renderLoc.theme, currentTheme)
    gl.uniform1f(renderLoc.reduce, reduceMotion.matches ? 1 : 0)
    gl.uniform2f(renderLoc.pointer, pointer.x, pointer.y)
    gl.uniform1f(renderLoc.pointerAct, pointer.strength)
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
  }

  function resize(): void {
    if (!hero || !canvas) return
    const rect = hero.getBoundingClientRect()
    width = Math.max(1, Math.round(rect.width))
    height = Math.max(1, Math.round(rect.height))
    aspect = width / height
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5)
    const cw = Math.max(1, Math.round(width * dpr))
    const ch = Math.max(1, Math.round(height * dpr))
    if (canvas.width !== cw || canvas.height !== ch) {
      canvas.width = cw
      canvas.height = ch
    }
    renderFrame()
  }

  function queueDrop(fromX: number, fromY: number, toX: number, toY: number, radius: number, strength: number): void {
    if (!programs || paused || reduceMotion.matches) return
    pendingDrops.push({ fromX, fromY, toX, toY, radius, strength })
    if (pendingDrops.length > 14) pendingDrops.shift()
  }

  function advanceSimulation(dt: number): void {
    sceneTime += dt

    currentTheme += (targetTheme - currentTheme) * Math.min(1, dt * 8)
    const ptrTarget = pointer.active ? 1 : 0
    pointer.strength += (ptrTarget - pointer.strength) * Math.min(1, dt * 6)

    if (sceneTime >= nextAmbientDrop) {
      nextAmbientDrop = sceneTime + 3.6 + Math.random() * 2.4
      const rx = 0.18 + Math.random() * 0.64
      const ry = 0.22 + Math.random() * 0.56
      queueDrop(rx, ry, rx, ry, 0.042, 0.095)
    }

    while (pendingDrops.length) {
      const d = pendingDrops.shift()
      if (d) applyDrop(d.fromX, d.fromY, d.toX, d.toY, d.radius, d.strength)
    }

    stepSim()
  }

  function tick(now: number): void {
    rafId = 0
    if (!programs || paused || !visible || document.hidden || reduceMotion.matches) return

    stepBudgetMs += lastTs === null ? STEP_MS : Math.min(now - lastTs, 50)
    lastTs = now
    if (stepBudgetMs + 0.000001 >= STEP_MS) {
      do {
        advanceSimulation(STEP_SECONDS)
        stepBudgetMs = Math.max(0, stepBudgetMs - STEP_MS)
      } while (stepBudgetMs + 0.000001 >= STEP_MS)
      renderFrame()
    }

    rafId = window.requestAnimationFrame(tick)
  }

  function start(): void {
    if (!programs || paused) return
    if (reduceMotion.matches) {
      currentTheme = targetTheme
      renderFrame()
      return
    }
    if (!rafId && visible && !document.hidden) {
      lastTs = null
      stepBudgetMs = 0
      rafId = window.requestAnimationFrame(tick)
    }
  }

  function stop(): void {
    if (rafId) {
      window.cancelAnimationFrame(rafId)
      rafId = 0
    }
  }

  function eventToUV(e: PointerEvent): { x: number; y: number } {
    if (!hero) return { x: 0.5, y: 0.5 }
    const rect = hero.getBoundingClientRect()
    const x = Math.min(1, Math.max(0, (e.clientX - rect.left) / Math.max(1, rect.width)))
    const y = Math.min(1, Math.max(0, 1 - (e.clientY - rect.top) / Math.max(1, rect.height)))
    return { x, y }
  }

  hero.addEventListener(
    'pointermove',
    (e) => {
      if (!programs || paused || reduceMotion.matches) return
      const { x, y } = eventToUV(e)
      if (pointer.hasPrev) {
        const dist = Math.hypot((x - pointer.prevX) * aspect, y - pointer.prevY)
        if (dist > 0.002) {
          const strength = Math.min(0.18, 0.06 + dist * 0.85)
          queueDrop(pointer.prevX, pointer.prevY, x, y, 0.036, strength)
        }
      } else {
        queueDrop(x, y, x, y, 0.042, 0.11)
      }
      pointer.prevX = x
      pointer.prevY = y
      pointer.x = x
      pointer.y = y
      pointer.active = true
      pointer.hasPrev = true
      start()
    },
    { passive: true },
  )

  hero.addEventListener(
    'pointerdown',
    (e) => {
      if (!programs || paused || reduceMotion.matches) return
      if (e.target instanceof Element && e.target.closest('button, a, input, textarea')) return
      const { x, y } = eventToUV(e)
      pointer.x = x
      pointer.y = y
      pointer.prevX = x
      pointer.prevY = y
      pointer.hasPrev = true
      queueDrop(x, y, x, y, 0.056, 0.34)
      start()
    },
    { passive: true },
  )

  hero.addEventListener(
    'pointerleave',
    () => {
      pointer.active = false
      pointer.hasPrev = false
    },
    { passive: true },
  )

  document.addEventListener('visibilitychange', () => {
    if (document.hidden) stop()
    else start()
  })

  if (reduceMotion.addEventListener) {
    reduceMotion.addEventListener('change', () => {
      if (reduceMotion.matches) {
        stop()
        currentTheme = targetTheme
        renderFrame()
      } else {
        start()
      }
    })
  }

  if (window.ResizeObserver) {
    new ResizeObserver(resize).observe(hero)
  } else {
    window.addEventListener('resize', resize, { passive: true })
  }

  if (window.IntersectionObserver) {
    new IntersectionObserver(
      (entries) => {
        visible = entries[0] ? entries[0].isIntersecting : true
        if (visible) start()
        else stop()
      },
      { threshold: 0.02 },
    ).observe(hero)
  }

  canvas.addEventListener('webglcontextlost', (event) => {
    event.preventDefault()
    stop()
    programs = null
    ping = null
    pong = null
    pendingDrops.length = 0
    pointer.hasPrev = false
  })
  canvas.addEventListener('webglcontextrestored', () => {
    if (!createTargets()) return
    programs = createPrograms()
    if (programs) {
      resize()
      start()
    }
  })

  resize()
  if (!paused) {
    queueDrop(0.36, 0.56, 0.36, 0.56, 0.052, 0.24)
    start()
  }

  return {
    get mode() {
      return useHalfFloat ? 'half-float' : 'packed-rgba8'
    },
    pause() {
      paused = true
      pointer.active = false
      pointer.hasPrev = false
      stop()
    },
    resume() {
      if (!paused) return
      paused = false
      resize()
      start()
    },
    setTheme(isLight: boolean) {
      targetTheme = isLight ? 1 : 0
      if (reduceMotion.matches) {
        currentTheme = targetTheme
        renderFrame()
      } else {
        start()
      }
    },
    drop(nx: number, ny: number, strength?: number) {
      queueDrop(nx, ny, nx, ny, 0.055, strength || 0.32)
      start()
    },
  }
}
