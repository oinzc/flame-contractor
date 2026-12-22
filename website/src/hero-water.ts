/**
 * Flame Contractor — Mode A: GPU Navier-Stokes Fluid Light Smoke (SG-F3 Palette)
 * Replaces the former water-ripple heightfield with a real-time WebGL2 RGBA16F ping-pong
 * Navier-Stokes fluid solver (molten amber x sunrise gold x cathedral cobalt x rose-ember):
 *  - Sub-stepped cursor velocity & dye splats with velvety vorticity confinement
 *  - Automatic idle Lissajous cruise after 2.6s of inactivity, instant snap to real pointer
 *  - Seamless Dark (#0f1012 obsidian glow) and Light (#fbfaf8 translucent stained-glass silk) rendering
 *  - Automatic analytical smoke-trail fallback when float FBOs are unavailable + prefers-reduced-motion calm static shader
 */

export interface HeroWaterHandle {
  mode: 'fluid-rgba16f' | 'fluid-fallback'
  setTheme(isLight: boolean): void
  drop(nx: number, ny: number, strength?: number): void
  pause(): void
  resume(): void
}

interface SingleFBO {
  texture: WebGLTexture
  fbo: WebGLFramebuffer
  width: number
  height: number
  texelX: number
  texelY: number
}

interface DoubleFBO {
  read: SingleFBO
  write: SingleFBO
  width: number
  height: number
  texelX: number
  texelY: number
  swap(): void
}

const FULLSCREEN_VERT = `
  attribute vec2 a_pos;
  varying vec2 v_uv;
  void main() {
    v_uv = a_pos * 0.5 + 0.5;
    gl_Position = vec4(a_pos, 0.0, 1.0);
  }
`

const FLUID_VERT = `
  attribute vec2 a_pos;
  uniform vec2 u_texelSize;
  varying vec2 v_uv;
  varying vec2 vL;
  varying vec2 vR;
  varying vec2 vT;
  varying vec2 vB;
  void main() {
    v_uv = a_pos * 0.5 + 0.5;
    vL = v_uv - vec2(u_texelSize.x, 0.0);
    vR = v_uv + vec2(u_texelSize.x, 0.0);
    vT = v_uv + vec2(0.0, u_texelSize.y);
    vB = v_uv - vec2(0.0, u_texelSize.y);
    gl_Position = vec4(a_pos, 0.0, 1.0);
  }
`

const SPLAT_FRAG = `
  precision highp float;
  uniform sampler2D u_target;
  uniform float u_aspect;
  uniform vec2 u_point;
  uniform vec3 u_color;
  uniform float u_radius;
  varying vec2 v_uv;
  void main() {
    vec2 p = v_uv - u_point;
    p.x *= u_aspect;
    vec3 splat = exp(-dot(p, p) / max(0.00008, u_radius)) * u_color;
    vec3 base = texture2D(u_target, v_uv).xyz;
    gl_FragColor = vec4(base + splat, 1.0);
  }
`

const CURL_FRAG = `
  precision highp float;
  uniform sampler2D u_velocity;
  varying vec2 v_uv;
  varying vec2 vL;
  varying vec2 vR;
  varying vec2 vT;
  varying vec2 vB;
  void main() {
    float L = texture2D(u_velocity, vL).y;
    float R = texture2D(u_velocity, vR).y;
    float T = texture2D(u_velocity, vT).x;
    float B = texture2D(u_velocity, vB).x;
    gl_FragColor = vec4(0.5 * (R - L - T + B), 0.0, 0.0, 1.0);
  }
`

const VORTICITY_FRAG = `
  precision highp float;
  uniform sampler2D u_velocity;
  uniform sampler2D u_curl;
  uniform float u_curlStrength;
  uniform float u_dt;
  varying vec2 v_uv;
  varying vec2 vL;
  varying vec2 vR;
  varying vec2 vT;
  varying vec2 vB;
  void main() {
    float L = texture2D(u_curl, vL).x;
    float R = texture2D(u_curl, vR).x;
    float T = texture2D(u_curl, vT).x;
    float B = texture2D(u_curl, vB).x;
    float C = texture2D(u_curl, v_uv).x;

    vec2 force = 0.5 * vec2(abs(T) - abs(B), abs(R) - abs(L));
    force /= length(force) + 0.0001;
    force *= u_curlStrength * C;
    force.y *= -1.0;

    vec2 vel = texture2D(u_velocity, v_uv).xy;
    vel += force * u_dt * 0.058;
    float mag = length(vel);
    if (mag > 2.4) vel = vel * (2.4 / mag);
    gl_FragColor = vec4(vel, 0.0, 1.0);
  }
`

const DIVERGENCE_FRAG = `
  precision highp float;
  uniform sampler2D u_velocity;
  varying vec2 v_uv;
  varying vec2 vL;
  varying vec2 vR;
  varying vec2 vT;
  varying vec2 vB;
  void main() {
    float L = texture2D(u_velocity, vL).x;
    float R = texture2D(u_velocity, vR).x;
    float T = texture2D(u_velocity, vT).y;
    float B = texture2D(u_velocity, vB).y;
    vec2 C = texture2D(u_velocity, v_uv).xy;
    if (vL.x < 0.0) L = -C.x;
    if (vR.x > 1.0) R = -C.x;
    if (vT.y > 1.0) T = -C.y;
    if (vB.y < 0.0) B = -C.y;
    gl_FragColor = vec4(0.5 * (R - L + T - B), 0.0, 0.0, 1.0);
  }
`

const CLEAR_FRAG = `
  precision highp float;
  uniform sampler2D u_texture;
  uniform float u_value;
  varying vec2 v_uv;
  void main() {
    gl_FragColor = u_value * texture2D(u_texture, v_uv);
  }
`

const PRESSURE_FRAG = `
  precision highp float;
  uniform sampler2D u_pressure;
  uniform sampler2D u_divergence;
  varying vec2 v_uv;
  varying vec2 vL;
  varying vec2 vR;
  varying vec2 vT;
  varying vec2 vB;
  void main() {
    float L = texture2D(u_pressure, vL).x;
    float R = texture2D(u_pressure, vR).x;
    float T = texture2D(u_pressure, vT).x;
    float B = texture2D(u_pressure, vB).x;
    float div = texture2D(u_divergence, v_uv).x;
    gl_FragColor = vec4((L + R + B + T - div) * 0.25, 0.0, 0.0, 1.0);
  }
`

const GRAD_SUBTRACT_FRAG = `
  precision highp float;
  uniform sampler2D u_pressure;
  uniform sampler2D u_velocity;
  varying vec2 v_uv;
  varying vec2 vL;
  varying vec2 vR;
  varying vec2 vT;
  varying vec2 vB;
  void main() {
    float L = texture2D(u_pressure, vL).x;
    float R = texture2D(u_pressure, vR).x;
    float T = texture2D(u_pressure, vT).x;
    float B = texture2D(u_pressure, vB).x;
    vec2 vel = texture2D(u_velocity, v_uv).xy;
    vel -= 0.5 * vec2(R - L, T - B);
    gl_FragColor = vec4(vel, 0.0, 1.0);
  }
`

const ADVECT_FRAG = `
  precision highp float;
  uniform sampler2D u_velocity;
  uniform sampler2D u_source;
  uniform float u_dt;
  uniform float u_dissipation;
  uniform float u_clampVel;
  varying vec2 v_uv;
  void main() {
    vec2 vel = texture2D(u_velocity, v_uv).xy;
    vec2 coord = clamp(v_uv - u_dt * vel, vec2(0.001), vec2(0.999));
    vec4 res = texture2D(u_source, coord) * u_dissipation;
    if (u_clampVel > 0.5) {
      float m = length(res.xy);
      if (m > 2.4) res.xy *= 2.4 / m;
    } else {
      res.rgb = clamp(res.rgb, vec3(0.0), vec3(2.8));
    }
    gl_FragColor = vec4(res.rgb, 1.0);
  }
`

const DISPLAY_FRAG = `
  precision highp float;
  uniform sampler2D u_dye;
  uniform vec2 u_resolution;
  uniform vec2 u_dyeTexel;
  uniform vec2 u_pointer;
  uniform float u_light;
  uniform vec4 u_card;
  varying vec2 v_uv;
  void main() {
    float aspect = u_resolution.x / max(1.0, u_resolution.y);
    // The release link and its text are DOM. Only bend the live smoke below its bezel.
    vec2 fromCenter = v_uv * u_resolution - u_card.xy;
    vec2 q = abs(fromCenter) - u_card.zw + 14.0;
    vec2 corner = max(q, 0.0);
    float sdf = length(corner) + min(max(q.x, q.y), 0.0) - 14.0;
    float inside = 1.0 - smoothstep(-1.0, 0.0, sdf);
    float rim = inside * smoothstep(-13.0, -1.0, sdf);
    vec2 normalXY = sign(fromCenter) * corner / max(length(corner), 0.001);
    vec2 bend = (normalXY * rim * 16.0 + fromCenter * inside * 0.04) / u_resolution;
    vec2 uv = clamp(v_uv - bend, vec2(0.0), vec2(1.0));
    vec2 p = vec2((uv.x - 0.5) * aspect, uv.y - 0.5);
    float edgeFade = smoothstep(0.0, 0.14, uv.y);

    vec3 dye = texture2D(u_dye, uv).rgb * edgeFade;
    if (rim > 0.0) {
      dye.r = texture2D(u_dye, uv - bend * 0.14).r * edgeFade;
      dye.b = texture2D(u_dye, uv + bend * 0.14).b * edgeFade;
    }
    float lumL = dot(texture2D(u_dye, uv - vec2(u_dyeTexel.x * 1.4, 0.0)).rgb, vec3(0.299, 0.587, 0.114));
    float lumR = dot(texture2D(u_dye, uv + vec2(u_dyeTexel.x * 1.4, 0.0)).rgb, vec3(0.299, 0.587, 0.114));
    float lumB = dot(texture2D(u_dye, uv - vec2(0.0, u_dyeTexel.y * 1.4)).rgb, vec3(0.299, 0.587, 0.114));
    float lumT = dot(texture2D(u_dye, uv + vec2(0.0, u_dyeTexel.y * 1.4)).rgb, vec3(0.299, 0.587, 0.114));
    vec3 normal = normalize(vec3((lumL - lumR) * 2.4, (lumB - lumT) * 2.4, 0.28));
    float spec = pow(max(0.0, dot(normal, normalize(vec3(-0.35, 0.55, 0.76)))), 14.0);
    float dyeDensity = clamp(length(dye) * 1.1, 0.0, 1.0);

    vec2 ptrP = vec2((u_pointer.x - 0.5) * aspect, u_pointer.y - 0.5);
    float ptrGlow = exp(-dot(p - ptrP, p - ptrP) * 26.0) * edgeFade;

    float emberCorner = exp(-dot(p - vec2(-0.56, -0.28), p - vec2(-0.56, -0.28)) * 2.4) * edgeFade;
    float cobaltCorner = exp(-dot(p - vec2(0.52, 0.30), p - vec2(0.52, 0.30)) * 2.2);

    // Dark obsidian theme (#0f1012 base — soft shoulder keeps glowing molten smoke rich while protecting AAA light-text contrast)
    vec3 darkBase = mix(vec3(0.0588, 0.0627, 0.0706), vec3(0.058, 0.069, 0.096), clamp(uv.y * 0.72 + uv.x * 0.28, 0.0, 1.0));
    darkBase += vec3(0.88, 0.36, 0.08) * (emberCorner * 0.085);
    darkBase += vec3(0.16, 0.42, 0.86) * (cobaltCorner * 0.10);
    vec3 darkCol = darkBase + dye * 0.74 + vec3(1.0, 0.86, 0.64) * (spec * dyeDensity * 0.18);
    darkCol += vec3(0.98, 0.56, 0.18) * (ptrGlow * 0.14);
    darkCol = darkCol / (1.0 + darkCol * 1.48);

    // Light warm-ivory theme (#fbfaf8 base with translucent stained-glass silk ribbons)
    vec3 lightBase = mix(vec3(0.9843, 0.9804, 0.9725), vec3(0.964, 0.970, 0.986), clamp(uv.y * 0.72 + uv.x * 0.28, 0.0, 1.0));
    lightBase = mix(lightBase, vec3(0.996, 0.946, 0.902), emberCorner * 0.28);
    lightBase = mix(lightBase, vec3(0.916, 0.952, 0.996), cobaltCorner * 0.24);
    float peak = max(max(dye.r, dye.g), dye.b) + 0.08;
    vec3 dyeTone = clamp(dye / peak, 0.0, 1.0);
    vec3 stainedSilk = clamp(vec3(0.988, 0.978, 0.968) - (vec3(1.0) - dyeTone) * 0.48, 0.0, 1.0);
    float silkAlpha = clamp(dyeDensity * 0.54, 0.0, 0.50);
    vec3 lightCol = mix(lightBase, stainedSilk, silkAlpha);
    lightCol += vec3(1.0, 0.97, 0.92) * (spec * dyeDensity * 0.20);
    lightCol = mix(lightCol, vec3(0.988, 0.882, 0.776), ptrGlow * 0.22);

    vec3 col = mix(darkCol, clamp(lightCol, 0.0, 1.0), u_light);
    col += vec3(1.0, 0.94, 0.88) * rim * rim * (0.07 + 0.09 * abs(normalXY.y));
    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
  }
`

const FALLBACK_FRAG = `
  precision highp float;
  uniform vec2 u_resolution;
  uniform float u_light;
  uniform vec4 u_trail[16];
  varying vec2 v_uv;
  void main() {
    float aspect = u_resolution.x / max(1.0, u_resolution.y);
    vec2 p = vec2(v_uv.x * aspect, v_uv.y);
    float edgeFade = smoothstep(0.0, 0.14, v_uv.y);
    vec3 darkCol = mix(vec3(0.0588, 0.0627, 0.0706), vec3(0.060, 0.070, 0.098), v_uv.y);
    vec3 lightCol = mix(vec3(0.9843, 0.9804, 0.9725), vec3(0.965, 0.971, 0.986), v_uv.y);
    for (int i = 0; i < 16; i++) {
      vec4 node = u_trail[i];
      if (node.z < 0.005) continue;
      vec2 np = vec2(node.x * aspect, node.y);
      float age = float(i) / 15.0;
      float rad = 0.04 + age * 0.09;
      float d = length(p - np);
      float puff = exp(-d * d / (rad * rad)) * node.z * (1.0 - age * 0.55) * edgeFade;
      vec3 tint = mix(vec3(1.05, 0.44, 0.08), vec3(0.22, 0.58, 1.12), smoothstep(0.3, 0.9, age));
      darkCol += tint * (puff * 0.34);
      vec3 lightTint = mix(vec3(0.97, 0.68, 0.44), vec3(0.62, 0.78, 0.97), smoothstep(0.3, 0.9, age));
      lightCol = mix(lightCol, lightTint, clamp(puff * 0.30, 0.0, 0.42));
    }
    darkCol = darkCol / (1.0 + darkCol * 0.82);
    gl_FragColor = vec4(clamp(mix(darkCol, lightCol, u_light), 0.0, 1.0), 1.0);
  }
`

const REDUCED_FRAG = `
  precision highp float;
  uniform vec2 u_resolution;
  uniform float u_light;
  varying vec2 v_uv;
  void main() {
    float aspect = u_resolution.x / max(1.0, u_resolution.y);
    vec2 p = vec2((v_uv.x - 0.5) * aspect, v_uv.y - 0.5);
    float edgeFade = smoothstep(0.0, 0.14, v_uv.y);
    float ember = exp(-dot(p - vec2(-0.45, -0.22), p - vec2(-0.45, -0.22)) * 2.2) * edgeFade;
    float cobalt = exp(-dot(p - vec2(0.45, 0.25), p - vec2(0.45, 0.25)) * 2.0);
    vec3 darkCol = mix(vec3(0.0588, 0.0627, 0.0706), vec3(0.060, 0.070, 0.098), v_uv.y);
    darkCol += vec3(0.90, 0.40, 0.10) * (ember * 0.13);
    darkCol += vec3(0.18, 0.48, 0.90) * (cobalt * 0.15);
    vec3 lightCol = mix(vec3(0.9843, 0.9804, 0.9725), vec3(0.966, 0.972, 0.986), v_uv.y);
    lightCol = mix(lightCol, vec3(0.992, 0.928, 0.874), ember * 0.32);
    lightCol = mix(lightCol, vec3(0.904, 0.946, 0.994), cobalt * 0.28);
    gl_FragColor = vec4(clamp(mix(darkCol, lightCol, u_light), 0.0, 1.0), 1.0);
  }
`

const IDLE_DELAY_MS = 2600
const CRUISE_CENTER: [number, number] = [0.34, 0.52]

export function initHeroWater(): HeroWaterHandle | null {
  const hero = document.querySelector<HTMLElement>('.hero')
  const canvas = document.getElementById('hero-water') as HTMLCanvasElement | null
  if (!hero || !canvas) return null

  const ctxOpts: WebGLContextAttributes = {
    alpha: false,
    antialias: false,
    depth: false,
    stencil: false,
    preserveDrawingBuffer: true,
    powerPreference: 'default',
  }

  const gl2 = canvas.getContext('webgl2', ctxOpts)
  const gl: WebGLRenderingContext | WebGL2RenderingContext | null =
    gl2 || canvas.getContext('webgl', ctxOpts)
  if (!gl) return null

  const isWebGL2 =
    typeof WebGL2RenderingContext !== 'undefined' && gl instanceof WebGL2RenderingContext

  let programs: WebGLProgram[] = []
  let textures: WebGLTexture[] = []
  let framebuffers: WebGLFramebuffer[] = []
  let quadBuf: WebGLBuffer | null = null

  function compile(vsSrc: string, fsSrc: string, label: string): WebGLProgram | null {
    if (!gl || gl.isContextLost()) return null
    const vs = gl.createShader(gl.VERTEX_SHADER)
    const fs = gl.createShader(gl.FRAGMENT_SHADER)
    if (!vs || !fs) return null
    gl.shaderSource(vs, vsSrc)
    gl.compileShader(vs)
    if (!gl.getShaderParameter(vs, gl.COMPILE_STATUS)) {
      console.warn(`HeroFluid [${label}] VS:`, gl.getShaderInfoLog(vs))
      gl.deleteShader(vs)
      gl.deleteShader(fs)
      return null
    }
    gl.shaderSource(fs, fsSrc)
    gl.compileShader(fs)
    if (!gl.getShaderParameter(fs, gl.COMPILE_STATUS)) {
      console.warn(`HeroFluid [${label}] FS:`, gl.getShaderInfoLog(fs))
      gl.deleteShader(vs)
      gl.deleteShader(fs)
      return null
    }
    const p = gl.createProgram()
    if (!p) {
      gl.deleteShader(vs)
      gl.deleteShader(fs)
      return null
    }
    gl.attachShader(p, vs)
    gl.attachShader(p, fs)
    gl.linkProgram(p)
    gl.deleteShader(vs)
    gl.deleteShader(fs)
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) {
      console.warn(`HeroFluid [${label}] link:`, gl.getProgramInfoLog(p))
      gl.deleteProgram(p)
      return null
    }
    programs.push(p)
    return p
  }

  function drawQuad(prog: WebGLProgram): void {
    if (!gl || !quadBuf) return
    const loc = gl.getAttribLocation(prog, 'a_pos')
    gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf)
    gl.enableVertexAttribArray(loc)
    gl.vertexAttribPointer(loc, 2, gl.FLOAT, false, 0, 0)
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
  }

  const u = (p: WebGLProgram, name: string) => gl.getUniformLocation(p, name)

  function createPipeline() {
    if (!gl || !isWebGL2 || gl.isContextLost()) return null
    const c = gl as WebGL2RenderingContext
    while (c.getError() !== c.NO_ERROR) {
      // drain prior GL errors
    }
    const extFloat = c.getExtension('EXT_color_buffer_float')
    const extHalf = c.getExtension('EXT_color_buffer_half_float')
    c.getExtension('OES_texture_float_linear')
    c.getExtension('OES_texture_half_float_linear')
    if (!extFloat && !extHalf) return null

    const makeSingle = (w: number, h: number, filter: number): SingleFBO | null => {
      const tex = c.createTexture()
      const fbo = c.createFramebuffer()
      if (!tex || !fbo) return null
      c.bindTexture(c.TEXTURE_2D, tex)
      c.texParameteri(c.TEXTURE_2D, c.TEXTURE_MIN_FILTER, filter)
      c.texParameteri(c.TEXTURE_2D, c.TEXTURE_MAG_FILTER, filter)
      c.texParameteri(c.TEXTURE_2D, c.TEXTURE_WRAP_S, c.CLAMP_TO_EDGE)
      c.texParameteri(c.TEXTURE_2D, c.TEXTURE_WRAP_T, c.CLAMP_TO_EDGE)
      c.texImage2D(c.TEXTURE_2D, 0, c.RGBA16F, w, h, 0, c.RGBA, c.HALF_FLOAT, null)
      c.bindFramebuffer(c.FRAMEBUFFER, fbo)
      c.framebufferTexture2D(c.FRAMEBUFFER, c.COLOR_ATTACHMENT0, c.TEXTURE_2D, tex, 0)
      const ok =
        c.checkFramebufferStatus(c.FRAMEBUFFER) === c.FRAMEBUFFER_COMPLETE &&
        c.getError() === c.NO_ERROR
      c.bindFramebuffer(c.FRAMEBUFFER, null)
      if (!ok) {
        c.deleteTexture(tex)
        c.deleteFramebuffer(fbo)
        return null
      }
      textures.push(tex)
      framebuffers.push(fbo)
      return { texture: tex, fbo, width: w, height: h, texelX: 1 / w, texelY: 1 / h }
    }

    const makeDouble = (w: number, h: number, filter: number): DoubleFBO | null => {
      const a = makeSingle(w, h, filter)
      const b = makeSingle(w, h, filter)
      if (!a || !b) return null
      return {
        read: a,
        write: b,
        width: w,
        height: h,
        texelX: 1 / w,
        texelY: 1 / h,
        swap() {
          const tmp = this.read
          this.read = this.write
          this.write = tmp
        },
      }
    }

    const pMark = programs.length
    const tMark = textures.length
    const fMark = framebuffers.length
    const rollbackFluid = () => {
      if (!c.isContextLost()) {
        while (programs.length > pMark) c.deleteProgram(programs.pop()!)
        while (textures.length > tMark) c.deleteTexture(textures.pop()!)
        while (framebuffers.length > fMark) c.deleteFramebuffer(framebuffers.pop()!)
      } else {
        programs.length = pMark
        textures.length = tMark
        framebuffers.length = fMark
      }
      return null
    }

    const velocity = makeDouble(160, 96, c.LINEAR)
    const dye = makeDouble(320, 192, c.LINEAR)
    const divergence = makeSingle(160, 96, c.NEAREST)
    const curl = makeSingle(160, 96, c.NEAREST)
    const pressure = makeDouble(160, 96, c.NEAREST)
    if (!velocity || !dye || !divergence || !curl || !pressure) return rollbackFluid()

    const splatProg = compile(FULLSCREEN_VERT, SPLAT_FRAG, 'Splat')
    const curlProg = compile(FLUID_VERT, CURL_FRAG, 'Curl')
    const vorticityProg = compile(FLUID_VERT, VORTICITY_FRAG, 'Vorticity')
    const divergenceProg = compile(FLUID_VERT, DIVERGENCE_FRAG, 'Divergence')
    const clearProg = compile(FULLSCREEN_VERT, CLEAR_FRAG, 'Clear')
    const pressureProg = compile(FLUID_VERT, PRESSURE_FRAG, 'Pressure')
    const gradSubProg = compile(FLUID_VERT, GRAD_SUBTRACT_FRAG, 'GradSub')
    const advectProg = compile(FULLSCREEN_VERT, ADVECT_FRAG, 'Advect')
    const displayProg = compile(FULLSCREEN_VERT, DISPLAY_FRAG, 'Display')
    if (
      !splatProg ||
      !curlProg ||
      !vorticityProg ||
      !divergenceProg ||
      !clearProg ||
      !pressureProg ||
      !gradSubProg ||
      !advectProg ||
      !displayProg
    ) {
      return rollbackFluid()
    }

    return {
      velocity,
      dye,
      divergence,
      curl,
      pressure,
      splat: {
        prog: splatProg,
        target: u(splatProg, 'u_target'),
        aspect: u(splatProg, 'u_aspect'),
        point: u(splatProg, 'u_point'),
        color: u(splatProg, 'u_color'),
        radius: u(splatProg, 'u_radius'),
      },
      curlPass: {
        prog: curlProg,
        texel: u(curlProg, 'u_texelSize'),
        velocity: u(curlProg, 'u_velocity'),
      },
      vorticity: {
        prog: vorticityProg,
        texel: u(vorticityProg, 'u_texelSize'),
        velocity: u(vorticityProg, 'u_velocity'),
        curl: u(vorticityProg, 'u_curl'),
        strength: u(vorticityProg, 'u_curlStrength'),
        dt: u(vorticityProg, 'u_dt'),
      },
      div: {
        prog: divergenceProg,
        texel: u(divergenceProg, 'u_texelSize'),
        velocity: u(divergenceProg, 'u_velocity'),
      },
      clear: {
        prog: clearProg,
        texture: u(clearProg, 'u_texture'),
        value: u(clearProg, 'u_value'),
      },
      pressurePass: {
        prog: pressureProg,
        texel: u(pressureProg, 'u_texelSize'),
        pressure: u(pressureProg, 'u_pressure'),
        divergence: u(pressureProg, 'u_divergence'),
      },
      gradSub: {
        prog: gradSubProg,
        texel: u(gradSubProg, 'u_texelSize'),
        pressure: u(gradSubProg, 'u_pressure'),
        velocity: u(gradSubProg, 'u_velocity'),
      },
      advect: {
        prog: advectProg,
        velocity: u(advectProg, 'u_velocity'),
        source: u(advectProg, 'u_source'),
        dt: u(advectProg, 'u_dt'),
        dissipation: u(advectProg, 'u_dissipation'),
        clampVel: u(advectProg, 'u_clampVel'),
      },
      display: {
        prog: displayProg,
        dye: u(displayProg, 'u_dye'),
        resolution: u(displayProg, 'u_resolution'),
        dyeTexel: u(displayProg, 'u_dyeTexel'),
        pointer: u(displayProg, 'u_pointer'),
        card: u(displayProg, 'u_card'),
        light: u(displayProg, 'u_light'),
      },
    }
  }

  let reducedProg: WebGLProgram | null = null
  let fallbackProg: WebGLProgram | null = null
  let locReducedRes: WebGLUniformLocation | null = null
  let locReducedLight: WebGLUniformLocation | null = null
  let locFbRes: WebGLUniformLocation | null = null
  let locFbLight: WebGLUniformLocation | null = null
  let locFbTrail: WebGLUniformLocation | null = null
  let fluid: ReturnType<typeof createPipeline> = null

  function initGlResources(): boolean {
    if (!gl || gl.isContextLost()) return false
    programs = []
    textures = []
    framebuffers = []
    quadBuf = gl.createBuffer()
    if (!quadBuf) return false
    gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf)
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW)

    reducedProg = compile(FULLSCREEN_VERT, REDUCED_FRAG, 'Reduced')
    fallbackProg = compile(FULLSCREEN_VERT, FALLBACK_FRAG, 'Fallback')
    if (!reducedProg || !fallbackProg) return false

    locReducedRes = u(reducedProg, 'u_resolution')
    locReducedLight = u(reducedProg, 'u_light')
    locFbRes = u(fallbackProg, 'u_resolution')
    locFbLight = u(fallbackProg, 'u_light')
    locFbTrail = u(fallbackProg, 'u_trail[0]')
    fluid = createPipeline()
    return true
  }

  if (!initGlResources()) return null

  function bindTex(unit: number, tex: WebGLTexture): void {
    if (!gl) return
    gl.activeTexture(gl.TEXTURE0 + unit)
    gl.bindTexture(gl.TEXTURE_2D, tex)
  }

  function clearFluid(): void {
    if (!gl || !fluid) return
    const all = [
      fluid.velocity.read,
      fluid.velocity.write,
      fluid.dye.read,
      fluid.dye.write,
      fluid.divergence,
      fluid.curl,
      fluid.pressure.read,
      fluid.pressure.write,
    ]
    gl.clearColor(0, 0, 0, 1)
    for (const f of all) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, f.fbo)
      gl.viewport(0, 0, f.width, f.height)
      gl.clear(gl.COLOR_BUFFER_BIT)
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
  }

  const versionCard = hero.querySelector<HTMLElement>('.hero-version-card')
  const cardRect = new Float32Array([-100, -100, 0, 0])
  let width = 1
  let height = 1
  const initialLight = document.documentElement.dataset.theme === 'light' ? 1 : 0
  let targetTheme = initialLight
  let currentTheme = initialLight

  function splat(
    x: number,
    y: number,
    dx: number,
    dy: number,
    color: [number, number, number],
    velR: number,
    dyeR: number,
  ): void {
    if (!gl || !fluid) return
    const aspect = width / Math.max(1, height)
    const sp = fluid.splat
    gl.useProgram(sp.prog)
    gl.uniform1i(sp.target, 0)
    gl.uniform1f(sp.aspect, aspect)
    gl.uniform2f(sp.point, x, y)

    bindTex(0, fluid.velocity.read.texture)
    gl.uniform3f(sp.color, dx, dy, 0)
    gl.uniform1f(sp.radius, velR)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.velocity.write.fbo)
    gl.viewport(0, 0, fluid.velocity.width, fluid.velocity.height)
    drawQuad(sp.prog)
    fluid.velocity.swap()

    bindTex(0, fluid.dye.read.texture)
    gl.uniform3f(sp.color, color[0], color[1], color[2])
    gl.uniform1f(sp.radius, dyeR)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.dye.write.fbo)
    gl.viewport(0, 0, fluid.dye.width, fluid.dye.height)
    drawQuad(sp.prog)
    fluid.dye.swap()

    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
  }

  function stepFluid(dt: number): void {
    if (!gl || !fluid) return
    const stepDt = Math.min(0.024, Math.max(0.004, dt))
    const velDiss = Math.pow(0.962, stepDt * 60)
    const dyeDiss = Math.pow(0.978, stepDt * 60)

    gl.useProgram(fluid.curlPass.prog)
    gl.uniform2f(fluid.curlPass.texel, fluid.velocity.texelX, fluid.velocity.texelY)
    bindTex(0, fluid.velocity.read.texture)
    gl.uniform1i(fluid.curlPass.velocity, 0)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.curl.fbo)
    gl.viewport(0, 0, fluid.curl.width, fluid.curl.height)
    drawQuad(fluid.curlPass.prog)

    gl.useProgram(fluid.vorticity.prog)
    gl.uniform2f(fluid.vorticity.texel, fluid.velocity.texelX, fluid.velocity.texelY)
    bindTex(0, fluid.velocity.read.texture)
    gl.uniform1i(fluid.vorticity.velocity, 0)
    bindTex(1, fluid.curl.texture)
    gl.uniform1i(fluid.vorticity.curl, 1)
    gl.uniform1f(fluid.vorticity.strength, 32.0)
    gl.uniform1f(fluid.vorticity.dt, stepDt)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.velocity.write.fbo)
    gl.viewport(0, 0, fluid.velocity.width, fluid.velocity.height)
    drawQuad(fluid.vorticity.prog)
    fluid.velocity.swap()

    gl.useProgram(fluid.div.prog)
    gl.uniform2f(fluid.div.texel, fluid.velocity.texelX, fluid.velocity.texelY)
    bindTex(0, fluid.velocity.read.texture)
    gl.uniform1i(fluid.div.velocity, 0)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.divergence.fbo)
    gl.viewport(0, 0, fluid.divergence.width, fluid.divergence.height)
    drawQuad(fluid.div.prog)

    gl.useProgram(fluid.clear.prog)
    bindTex(0, fluid.pressure.read.texture)
    gl.uniform1i(fluid.clear.texture, 0)
    gl.uniform1f(fluid.clear.value, 0.8)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.pressure.write.fbo)
    gl.viewport(0, 0, fluid.pressure.width, fluid.pressure.height)
    drawQuad(fluid.clear.prog)
    fluid.pressure.swap()

    gl.useProgram(fluid.pressurePass.prog)
    gl.uniform2f(fluid.pressurePass.texel, fluid.velocity.texelX, fluid.velocity.texelY)
    bindTex(1, fluid.divergence.texture)
    gl.uniform1i(fluid.pressurePass.divergence, 1)
    gl.uniform1i(fluid.pressurePass.pressure, 0)
    gl.viewport(0, 0, fluid.pressure.width, fluid.pressure.height)
    for (let i = 0; i < 14; i++) {
      bindTex(0, fluid.pressure.read.texture)
      gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.pressure.write.fbo)
      drawQuad(fluid.pressurePass.prog)
      fluid.pressure.swap()
    }

    gl.useProgram(fluid.gradSub.prog)
    gl.uniform2f(fluid.gradSub.texel, fluid.velocity.texelX, fluid.velocity.texelY)
    bindTex(0, fluid.pressure.read.texture)
    gl.uniform1i(fluid.gradSub.pressure, 0)
    bindTex(1, fluid.velocity.read.texture)
    gl.uniform1i(fluid.gradSub.velocity, 1)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.velocity.write.fbo)
    gl.viewport(0, 0, fluid.velocity.width, fluid.velocity.height)
    drawQuad(fluid.gradSub.prog)
    fluid.velocity.swap()

    gl.useProgram(fluid.advect.prog)
    bindTex(0, fluid.velocity.read.texture)
    gl.uniform1i(fluid.advect.velocity, 0)
    bindTex(1, fluid.velocity.read.texture)
    gl.uniform1i(fluid.advect.source, 1)
    gl.uniform1f(fluid.advect.dt, stepDt)
    gl.uniform1f(fluid.advect.dissipation, velDiss)
    gl.uniform1f(fluid.advect.clampVel, 1.0)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.velocity.write.fbo)
    gl.viewport(0, 0, fluid.velocity.width, fluid.velocity.height)
    drawQuad(fluid.advect.prog)
    fluid.velocity.swap()

    bindTex(0, fluid.velocity.read.texture)
    gl.uniform1i(fluid.advect.velocity, 0)
    bindTex(1, fluid.dye.read.texture)
    gl.uniform1i(fluid.advect.source, 1)
    gl.uniform1f(fluid.advect.dissipation, dyeDiss)
    gl.uniform1f(fluid.advect.clampVel, 0.0)
    gl.bindFramebuffer(gl.FRAMEBUFFER, fluid.dye.write.fbo)
    gl.viewport(0, 0, fluid.dye.width, fluid.dye.height)
    drawQuad(fluid.advect.prog)
    fluid.dye.swap()

    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
  }

  function samplePalette(phase: number): [number, number, number] {
    const palette: [number, number, number][] = [
      [1.14, 0.42, 0.08], // Molten Amber
      [1.08, 0.72, 0.22], // Sunrise Gold
      [0.22, 0.58, 1.18], // Cathedral Cobalt
      [1.02, 0.30, 0.28], // Rose Ember
    ]
    const scaled = ((phase % palette.length) + palette.length) % palette.length
    const i0 = Math.floor(scaled)
    const i1 = (i0 + 1) % palette.length
    const f = scaled - i0
    const s = f * f * (3 - 2 * f)
    return [
      palette[i0][0] + (palette[i1][0] - palette[i0][0]) * s,
      palette[i0][1] + (palette[i1][1] - palette[i0][1]) * s,
      palette[i0][2] + (palette[i1][2] - palette[i0][2]) * s,
    ]
  }

  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)')
  let paused = false
  let visible = true
  let rafId = 0
  let lastTs: number | null = null
  let cruisePhase = 0
  let hasRealPointer = false
  let isIdleCruise = true
  let lastMoveAt = 0
  let targetX = CRUISE_CENTER[0]
  let targetY = CRUISE_CENTER[1]
  let cursorX = CRUISE_CENTER[0]
  let cursorY = CRUISE_CENTER[1]
  let velX = 0
  let velY = 0
  let smoothSpeed = 0
  let colorCycle = 0
  const fbTrail = new Float32Array(16 * 4)

  function seedOpeningSwirl(): void {
    if (!fluid) return
    clearFluid()
    const base = cruisePhase - 0.65
    let px = CRUISE_CENTER[0] + 0.18 * Math.sin(base * 1.15)
    let py = CRUISE_CENTER[1] + 0.20 * Math.sin(base * 2.3)
    for (let i = 1; i <= 6; i++) {
      const ph = base + (i / 6) * 0.65
      const nx = CRUISE_CENTER[0] + 0.18 * Math.sin(ph * 1.15)
      const ny = CRUISE_CENTER[1] + 0.20 * Math.sin(ph * 2.3)
      const col = samplePalette(i * 0.45)
      splat(
        nx,
        ny,
        (nx - px) * 4.5,
        (ny - py) * 4.5,
        [col[0] * 0.72, col[1] * 0.72, col[2] * 0.72],
        0.0062,
        0.0032,
      )
      stepFluid(1 / 60)
      px = nx
      py = ny
    }
  }

  function injectRadialBurst(nx: number, ny: number, strength = 0.55): void {
    if (paused || reduceMotion.matches) return
    if (fluid) {
      for (let i = 0; i < 3; i++) {
        const angle = colorCycle + i * ((Math.PI * 2) / 3)
        const col = samplePalette(colorCycle + i * 0.85)
        splat(
          nx + Math.cos(angle) * 0.014,
          ny + Math.sin(angle) * 0.014,
          Math.cos(angle + 0.9) * strength,
          Math.sin(angle + 0.9) * strength,
          [col[0] * 0.85, col[1] * 0.85, col[2] * 0.85],
          0.0074,
          0.004,
        )
      }
    } else {
      fbTrail[0] = nx
      fbTrail[1] = ny
      fbTrail[2] = Math.min(1, strength)
    }
  }

  function renderFrame(): void {
    if (!gl || gl.isContextLost() || !reducedProg || !fallbackProg) return
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    gl.viewport(0, 0, canvas!.width, canvas!.height)
    gl.disable(gl.BLEND)

    if (reduceMotion.matches) {
      gl.useProgram(reducedProg)
      gl.uniform2f(locReducedRes, width, height)
      gl.uniform1f(locReducedLight, currentTheme)
      drawQuad(reducedProg)
      return
    }

    if (fluid) {
      gl.useProgram(fluid.display.prog)
      bindTex(0, fluid.dye.read.texture)
      gl.uniform1i(fluid.display.dye, 0)
      gl.uniform2f(fluid.display.resolution, width, height)
      gl.uniform2f(fluid.display.dyeTexel, fluid.dye.texelX, fluid.dye.texelY)
      gl.uniform2f(fluid.display.pointer, cursorX, cursorY)
      gl.uniform4fv(fluid.display.card, cardRect)
      gl.uniform1f(fluid.display.light, currentTheme)
      drawQuad(fluid.display.prog)
    } else {
      gl.useProgram(fallbackProg)
      gl.uniform2f(locFbRes, width, height)
      gl.uniform1f(locFbLight, currentTheme)
      gl.uniform4fv(locFbTrail, fbTrail)
      drawQuad(fallbackProg)
    }
  }

  function tick(now: number): void {
    rafId = 0
    if (paused || !visible || document.hidden || reduceMotion.matches) return
    const dt = lastTs === null ? 1 / 60 : Math.min(0.05, Math.max(0.001, (now - lastTs) / 1000))
    lastTs = now

    currentTheme += (targetTheme - currentTheme) * Math.min(1, dt * 10)

    if (!hasRealPointer || now - lastMoveAt > IDLE_DELAY_MS) {
      isIdleCruise = true
      cruisePhase += dt
      const vx = CRUISE_CENTER[0] + 0.18 * Math.sin(cruisePhase * 1.15)
      const vy = CRUISE_CENTER[1] + 0.20 * Math.sin(cruisePhase * 2.3)
      const blend = Math.min(1, dt * 3.8)
      targetX += (vx - targetX) * blend
      targetY += (vy - targetY) * blend
    }

    const prevX = cursorX
    const prevY = cursorY
    const k = isIdleCruise ? Math.min(1, dt * 10) : Math.min(1, dt * 24)
    cursorX += (targetX - cursorX) * k
    cursorY += (targetY - cursorY) * k

    const dx = cursorX - prevX
    const dy = cursorY - prevY
    const dist = Math.hypot(dx, dy)
    const instVx = dt > 0.0001 ? dx / dt : 0
    const instVy = dt > 0.0001 ? dy / dt : 0
    const vk = Math.min(1, dt * 14)
    velX += (instVx - velX) * vk
    velY += (instVy - velY) * vk
    smoothSpeed = Math.hypot(velX, velY)
    colorCycle += dt * 0.45 + dist * 3.6

    if (fluid) {
      if (dist > 0.0004) {
        const sub = Math.min(6, Math.max(1, Math.ceil(dist / 0.012)))
        const impulse = Math.min(0.95, Math.max(0.22, smoothSpeed * 0.48))
        const dirX = dx / Math.max(1e-5, dist)
        const dirY = dy / Math.max(1e-5, dist)
        const dyeGain = Math.min(1.15, Math.max(0.45, smoothSpeed * 0.95)) / Math.sqrt(sub)
        for (let s = 1; s <= sub; s++) {
          const frac = s / sub
          const c = samplePalette(colorCycle + frac * 0.22)
          splat(
            prevX + dx * frac,
            prevY + dy * frac,
            dirX * impulse,
            dirY * impulse,
            [c[0] * dyeGain, c[1] * dyeGain, c[2] * dyeGain],
            0.0062,
            0.0032,
          )
        }
      }
      stepFluid(dt)
    } else {
      const dec = Math.exp(-dt * 1.4)
      for (let i = 0; i < 16; i++) fbTrail[i * 4 + 2] *= dec
      if (dist > 0.005) {
        for (let i = 15; i > 0; i--) {
          fbTrail[i * 4] = fbTrail[(i - 1) * 4]
          fbTrail[i * 4 + 1] = fbTrail[(i - 1) * 4 + 1]
          fbTrail[i * 4 + 2] = fbTrail[(i - 1) * 4 + 2]
        }
        fbTrail[0] = cursorX
        fbTrail[1] = cursorY
        fbTrail[2] = Math.min(1, Math.max(0.5, smoothSpeed * 1.5))
      }
    }

    renderFrame()
    rafId = window.requestAnimationFrame(tick)
  }

  function stop(): void {
    if (rafId) {
      window.cancelAnimationFrame(rafId)
      rafId = 0
    }
    lastTs = null
  }

  function start(): void {
    if (paused || !visible || document.hidden) return
    if (reduceMotion.matches) {
      stop()
      currentTheme = targetTheme
      renderFrame()
      return
    }
    if (!rafId) {
      lastTs = null
      rafId = window.requestAnimationFrame(tick)
    }
  }

  function resize(): void {
    if (!hero || !canvas) return
    const rect = hero.getBoundingClientRect()
    if (rect.width < 2 || rect.height < 2) return
    if (versionCard) {
      const card = versionCard.getBoundingClientRect()
      cardRect.set([
        card.left - rect.left + card.width / 2,
        rect.bottom - card.bottom + card.height / 2,
        card.width / 2,
        card.height / 2,
      ])
    }
    width = Math.max(1, Math.round(rect.width))
    height = Math.max(1, Math.round(rect.height))
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5)
    const cw = Math.max(1, Math.round(width * dpr))
    const ch = Math.max(1, Math.round(height * dpr))
    if (canvas.width !== cw || canvas.height !== ch) {
      canvas.width = cw
      canvas.height = ch
    }
    renderFrame()
  }

  function eventToUV(e: PointerEvent): { x: number; y: number } {
    const rect = hero!.getBoundingClientRect()
    const x = Math.min(1, Math.max(0, (e.clientX - rect.left) / Math.max(1, rect.width)))
    const y = Math.min(1, Math.max(0, 1 - (e.clientY - rect.top) / Math.max(1, rect.height)))
    return { x, y }
  }

  hero.addEventListener(
    'pointermove',
    (e) => {
      if (paused || reduceMotion.matches) return
      const { x, y } = eventToUV(e)
      if (!hasRealPointer || isIdleCruise) {
        cursorX = x
        cursorY = y
        velX = 0
        velY = 0
      }
      hasRealPointer = true
      isIdleCruise = false
      lastMoveAt = performance.now()
      targetX = x
      targetY = y
      start()
    },
    { passive: true },
  )

  hero.addEventListener(
    'pointerdown',
    (e) => {
      if (paused || reduceMotion.matches) return
      if (e.target instanceof Element && e.target.closest('button, a, input, textarea')) return
      const { x, y } = eventToUV(e)
      hasRealPointer = true
      isIdleCruise = false
      lastMoveAt = performance.now()
      cursorX = x
      cursorY = y
      targetX = x
      targetY = y
      injectRadialBurst(x, y, 0.62)
      start()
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
    const observer = new ResizeObserver(resize)
    observer.observe(hero)
    if (versionCard) observer.observe(versionCard)
    const copy = hero.querySelector('.hero-copy')
    if (copy) observer.observe(copy)
    void document.fonts.ready.then(resize)
  } else {
    window.addEventListener('resize', resize, { passive: true })
  }

  if (window.IntersectionObserver) {
    new IntersectionObserver(
      (entries) => {
        visible = entries[0] ? entries[0].isIntersecting : true
        if (visible) {
          resize()
          start()
        } else {
          stop()
        }
      },
      { threshold: 0.02 },
    ).observe(hero)
  }

  canvas.addEventListener('webglcontextlost', (event) => {
    event.preventDefault()
    stop()
    fluid = null
    reducedProg = null
    fallbackProg = null
    programs = []
    textures = []
    framebuffers = []
    quadBuf = null
  })

  canvas.addEventListener('webglcontextrestored', () => {
    if (initGlResources()) {
      resize()
      seedOpeningSwirl()
      start()
    }
  })

  canvas.dataset.fluidReady = 'true'
  resize()
  seedOpeningSwirl()
  start()

  return {
    get mode() {
      return fluid ? 'fluid-rgba16f' : 'fluid-fallback'
    },
    pause() {
      paused = true
      stop()
    },
    resume() {
      if (!paused) return
      paused = false
      start()
    },
    setTheme(isLight: boolean) {
      targetTheme = isLight ? 1 : 0
      currentTheme = targetTheme
      if (reduceMotion.matches || paused || !visible) {
        renderFrame()
      } else {
        renderFrame()
        start()
      }
    },
    drop(nx: number, ny: number, strength?: number) {
      injectRadialBurst(nx, ny, strength ?? 0.55)
      start()
    },
  }
}
