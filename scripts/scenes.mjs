// Original, seamless landscape loops. Run with Node and FFmpeg from the repository root.
import { spawn } from 'node:child_process'
import { once } from 'node:events'

const w = 540,
  h = 960,
  frames = 240,
  horizon = 530,
  tau = Math.PI * 2
const palettes = {
  'Alpine glow': ['191444', '7645ae', 'fa8e88', 'ffe8a6', 'b95f94', '321956', '120e30'],
  'Blue hour': ['061732', '095f99', '69dcde', 'e1ffff', '3588a9', '113455', '05142a'],
  'Golden valley': ['502455', 'dc545a', 'ffb248', 'fff7bf', 'd36a42', '782641', '270e29'],
}
function rgb(hex) {
  return hex.match(/../g).map((v) => parseInt(v, 16))
}
function mix(a, b, t) {
  return a.map((v, i) => Math.round(v + (b[i] - v) * Math.max(0, Math.min(1, t))))
}
for (const [name, colors] of Object.entries(palettes)) {
  const [night, mid, dawn, sun, haze, rock, dark] = colors.map(rgb)
  const dst = 'assets/backgrounds/' + name + '.mp4'
  const proc = spawn(
    'ffmpeg',
    [
      '-loglevel',
      'error',
      '-n',
      '-f',
      'rawvideo',
      '-pix_fmt',
      'rgb24',
      '-s',
      w + 'x' + h,
      '-r',
      '30',
      '-i',
      '-',
      '-c:v',
      'libx264',
      '-crf',
      '19',
      '-pix_fmt',
      'yuv420p',
      '-movflags',
      '+faststart',
      dst,
    ],
    { stdio: ['pipe', 'ignore', 'inherit'] },
  )
  const scene = Buffer.alloc(w * h * 3)
  function dot(x, y, c) {
    let i = (y * w + x) * 3
    scene[i] = c[0]
    scene[i + 1] = c[1]
    scene[i + 2] = c[2]
  }
  let seed = name.charCodeAt(0)
  const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647
  const cx = name === 'Blue hour' ? 325 : 242,
    cy = 325
  for (let y = 0; y < horizon; y++) {
    const sky = y < 270 ? mix(night, mid, y / 270) : mix(mid, dawn, (y - 270) / 165)
    for (let x = 0; x < w; x++) {
      const d = Math.hypot(x - cx, y - cy)
      let c = mix(sky, sun, Math.exp((-d * d) / 24500) * 0.48)
      if (d < 76) c = mix(sun, dawn, (y - cy + 76) / 200)
      dot(x, y, c)
    }
  }
  const stars = Array.from({ length: 250 }, () => [
    Math.floor(rand() * w),
    Math.floor(rand() * 260),
    rand(),
  ])
  for (let layer = 0; layer < 7; layer++) {
    const phi = tau * rand(),
      sign = layer % 2 === 0 ? 1 : -1
    let noise = 0
    for (let x = 0; x < w; x++) {
      noise = noise * 0.92 + rand() * 4 - 2
      const level =
        381 + layer * 24 + Math.sin(x * 0.018 + phi) * 23 + Math.sin(x * 0.05 + phi) * 5 + noise
      const top = Math.floor(level + sign * (x - w / 2) * 0.31 - Math.abs(x - w / 2) * 0.14)
      const base = mix(haze, rock, layer / 5)
      for (let y = top; y < horizon; y++) dot(x, y, mix(base, layer < 5 ? dawn : dark, (y - top) / 215))
    }
  }
  for (let t = 0; t < frames; t++) {
    const angle = (t * tau) / frames
    for (const [x, y, s] of stars) dot(x, y, mix(mid, sun, 0.45 + 0.45 * Math.sin(angle + s * tau)))
    for (let y = horizon; y < h; y++) {
      const f = (y - horizon) / (h - horizon)
      const sy = Math.floor(horizon - 1 - f * 399)
      const ripple = angle * 3 + Math.log(0.04 + f) * 112
      const shift = (1 + f * 13) * Math.sin(ripple + Math.sin(7 * angle + f * 314))
      const wave = 5 + f * 39
      for (let x = 0; x < w; x++) {
        const a = Math.sin(x / wave + ripple)
        const sx = Math.max(0, Math.min(w - 1, Math.floor(x + shift + a * wave * 0.53)))
        const i = (sy * w + sx) * 3,
          j = (y * w + x) * 3
        const shine =
          Math.max(0, 1 - Math.abs(sx - cx) / (74 + f * 25)) *
          Math.max(0, Math.sin(ripple * 2 + a * 1.3) - 0.3)
        const fade = 0.24 + f * 0.62
        for (let k = 0; k < 3; k++)
          scene[j + k] = Math.min(255, scene[i + k] * (1 - fade) + dark[k] * fade + sun[k] * shine * 0.62)
      }
    }
    if (!proc.stdin.write(Buffer.from(scene))) await once(proc.stdin, 'drain')
  }
  proc.stdin.end()
  if ((await once(proc, 'close'))[0]) throw Error(dst)
}
