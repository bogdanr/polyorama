#!/usr/bin/env python3
"""Time machine preview: draws the scene's GLSL (agent assets `timemachine/`) in headless Chromium
(WebGL2, the same GLSL ES 3.00 the walls compile) and writes a PNG, one or several walls side by side.

  preview.py tunnel -o out.png [--walls 3] [--hero 1.5] [--t 12] [--size 640x360] [-u name=value ...]
             [--tex u_name=file.png ...]

Uniforms every pass gets: u_res, u_place (x0, span, total), u_hero, u_time, u_seed, u_noise.
Others come from -u (floats; a,b,c = a vector). Stdlib only. Chromium's profile stays on DATA.
"""
import argparse, base64, json, os, re, subprocess, sys, tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
GLSL = os.path.abspath(os.path.join(HERE, '..', '..', 'agent', 'src', 'main', 'assets', 'timemachine'))
DATA = '/mnt/nvme0n1p6/hy300/tmp'

PAGE = r"""<!doctype html><meta charset=utf-8><body style="margin:0;background:#000"><canvas id=c></canvas><pre id=out></pre>__IMGS__<script>
const cfg = __CFG__;
function noiseBytes() { // MoodEngine.noiseBytes(): xorshift32, top byte
  const n = 256 * 256 * 4, out = new Uint8Array(n); let x = 0x9E3779B9 | 0;
  for (let i = 0; i < n; i++) { x ^= x << 13; x ^= x >>> 17; x ^= x << 5; out[i] = x >>> 24; }
  return out;
}
function main() {
  const c = document.getElementById('c');
  c.width = cfg.w * cfg.walls; c.height = cfg.h;
  const gl = c.getContext('webgl2', {preserveDrawingBuffer: true, antialias: false, alpha: false});
  if (!gl) throw new Error('no webgl2');
  function sh(type, src) {
    const s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s));
    return s;
  }
  const p = gl.createProgram();
  gl.attachShader(p, sh(gl.VERTEX_SHADER, cfg.vs)); gl.attachShader(p, sh(gl.FRAGMENT_SHADER, cfg.fs));
  gl.linkProgram(p);
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
  gl.useProgram(p);
  const U = n => gl.getUniformLocation(p, n);
  let unit = 0;
  const noise = gl.createTexture(); gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, noise);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 256, 256, 0, gl.RGBA, gl.UNSIGNED_BYTE, noiseBytes());
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
  gl.uniform1i(U('u_noise'), unit++);
  // Textures as the wall uploads a bitmap: first row at v = 0, premultiplied. One per wall where the name has {wall}.
  const texs = {};
  for (const [name, urls] of Object.entries(cfg.tex)) {
    texs[name] = {unit: unit, ids: []};
    gl.uniform1i(U(name), unit++);
    for (const url of urls) {
      const img = document.getElementById(url);
      const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      texs[name].ids.push(t);
    }
  }
  for (const [name, v] of Object.entries(cfg.uniforms)) {
    const l = U(name); if (!l) continue;
    if (v.length == 1) gl.uniform1f(l, v[0]); else if (v.length == 2) gl.uniform2f(l, ...v);
    else if (v.length == 3) gl.uniform3f(l, ...v); else gl.uniform4f(l, ...v);
  }
  gl.uniform1f(U('u_time'), cfg.t); gl.uniform1f(U('u_seed'), cfg.seed); gl.uniform1f(U('u_hero'), cfg.hero);
  gl.uniform2f(U('u_res'), cfg.w, cfg.h);
  const t0 = performance.now();
  for (let k = 0; k < cfg.walls; k++) {
    const wall = cfg.first + k;
    gl.viewport(k * cfg.w, 0, cfg.w, cfg.h);
    gl.uniform3f(U('u_place'), wall, 1, cfg.total);
    for (const t of Object.values(texs)) { gl.activeTexture(gl.TEXTURE0 + t.unit); gl.bindTexture(gl.TEXTURE_2D, t.ids[Math.min(k, t.ids.length - 1)]); }
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  }
  gl.finish();
  document.getElementById('out').textContent = 'PNG:' + c.toDataURL('image/png') + ':END ms=' + (performance.now() - t0).toFixed(1);
}
// Everything runs inside the load event (the images are in the page), so the dump waits for it.
window.onload = () => { try { main(); } catch (e) { document.getElementById('out').textContent = 'ERR:' + e.message + ':END'; } };
</script>"""

VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""


def source(name):
    """common.glsl + <name>.glsl, as the wall builds it (TimeMachineDraw)."""
    def rd(n):
        return open(os.path.join(GLSL, n), encoding='utf-8').read()
    return '#version 300 es\nprecision highp float;\nprecision highp int;\n' + rd('common.glsl') + '\n#line 1 1\n' + rd(name + '.glsl')


def main():
    a = argparse.ArgumentParser()
    a.add_argument('shader')
    a.add_argument('-o', default=os.path.join(DATA, 'time-machine', 'out.png'))
    a.add_argument('--walls', type=int, default=3, help='walls drawn side by side')
    a.add_argument('--first', type=int, default=0)
    a.add_argument('--total', type=float, default=0, help='walls in the room (default: --walls)')
    a.add_argument('--hero', type=float, default=-1, help='hero centre in wall widths (default: middle)')
    a.add_argument('--t', type=float, default=10)
    a.add_argument('--seed', type=float, default=7)
    a.add_argument('--size', default='640x360')
    a.add_argument('-u', action='append', default=[])
    a.add_argument('--tex', action='append', default=[])
    o = a.parse_args()
    w, h = map(int, o.size.split('x'))
    total = o.total or o.walls
    tex = {}
    imgs = []
    for kv in o.tex:
        k, f = kv.split('=', 1)
        files = [f.replace('{wall}', str(o.first + i)) for i in range(o.walls)] if '{wall}' in f else [f]
        tex[k] = []
        for x in files:
            imgs.append('<img hidden id="i%d" src="data:image/png;base64,%s">' % (len(imgs), base64.b64encode(open(x, 'rb').read()).decode()))
            tex[k].append('i%d' % (len(imgs) - 1))
    cfg = dict(w=w, h=h, walls=o.walls, first=o.first, total=total, hero=o.hero if o.hero >= 0 else total / 2,
               t=o.t, seed=o.seed, vs=VS, fs=source(o.shader), tex=tex,
               uniforms={kv.split('=')[0]: [float(x) for x in kv.split('=')[1].split(',')] for kv in o.u})
    tmp = os.path.join(DATA, 'time-machine')
    os.makedirs(tmp, exist_ok=True)
    page = os.path.join(tmp, 'page-%d.html' % os.getpid())
    open(page, 'w', encoding='utf-8').write(PAGE.replace('__CFG__', json.dumps(cfg)).replace('__IMGS__', ''.join(imgs)))
    env = dict(os.environ, HOME=os.path.join(DATA, 'chromium'), XDG_CONFIG_HOME=os.path.join(DATA, 'chromium'),
               XDG_CACHE_HOME=os.path.join(DATA, 'chromium'), TMPDIR=DATA)
    cmd = ['chromium', '--headless=new', '--no-sandbox', '--user-data-dir=' + os.path.join(DATA, 'chromium', 'prof-tm'),
           '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--hide-scrollbars',
           '--virtual-time-budget=20000', '--dump-dom', 'file://' + page]
    try:
        r = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=180)
        dom = r.stdout
        if os.environ.get('TM_KEEP'): sys.stderr.write(r.stderr[-1500:])
    finally:
        if not os.environ.get('TM_KEEP'): os.unlink(page)
    pre = re.search(r'<pre id="out">(.*?)</pre>', dom, re.S)
    dom = pre.group(1) if pre else ''
    m = re.search(r'ERR:(.*?):END', dom, re.S)
    if m:
        sys.exit('shader: ' + m.group(1).replace('&gt;', '>').replace('&lt;', '<').replace('&amp;', '&'))
    m = re.search(r'PNG:data:image/png;base64,([^:]*):END ms=([\d.]+)', dom)
    if not m:
        sys.exit('no picture (chromium said: %s)' % dom[:300])
    open(o.o, 'wb').write(base64.b64decode(m.group(1)))
    print('%s  %dx%d  %s ms' % (o.o, w * o.walls, h, m.group(2)))


if __name__ == '__main__':
    main()
