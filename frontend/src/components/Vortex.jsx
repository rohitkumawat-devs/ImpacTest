import { useEffect, useRef } from 'react'

// [height 0..1, radius as fraction of hero height] — the funnel silhouette
const PROFILE = [[-0.05, 0.47], [0, 0.4], [0.14, 0.29], [0.27, 0.212], [0.41, 0.153], [0.56, 0.117], [0.73, 0.106], [0.83, 0.118], [0.88, 0.14]]
const BOTTOM = 0.88

function radiusAt(v) {
  for (let i = 1; i < PROFILE.length; i++) {
    const [b, rb] = PROFILE[i]
    const [a, ra] = PROFILE[i - 1]
    if (v <= b) {
      const t = (v - a) / (b - a)
      return ra + (rb - ra) * t
    }
  }
  return PROFILE.at(-1)[1]
}

const rnd = (a, b) => a + Math.random() * (b - a)

// bands: heights (0..1) that light up red; active: index of hovered band or null
export default function Vortex({ bands, active, centerX = 0.644 }) {
  const ref = useRef(null)
  const activeRef = useRef(active)
  useEffect(() => {
    activeRef.current = active
  }, [active])

  useEffect(() => {
    const canvas = ref.current
    const ctx = canvas.getContext('2d')
    const glow = document.createElement('canvas')
    const gctx = glow.getContext('2d')
    const still = matchMedia('(prefers-reduced-motion: reduce)').matches
    let W = 0, H = 0, raf = 0

    // strands come in loose bundles so the surface has visible ribbons
    const strands = Array.from({ length: 34 }, (_, b) => {
      const base = (b / 34) * Math.PI * 2 + rnd(-0.1, 0.1)
      const twist = -rnd(5.2, 6.4) * (b % 11 === 0 ? -0.8 : 1)
      return Array.from({ length: 6 }, () => ({
        phase: base + rnd(-0.13, 0.13), twist: twist + rnd(-0.25, 0.25),
        scale: rnd(0.93, 1.07), alpha: rnd(0.07, 0.3), wobble: rnd(0, 6.28),
      }))
    }).flat()

    const dust = Array.from({ length: 520 }, (_, i) => ({
      v: Math.random(), a: rnd(0, 6.28), s: i < 130 ? rnd(1.15, 2.6) : rnd(0.7, 1.15),
      size: rnd(0.4, 1.4), speed: rnd(0.1, 0.45), waist: i < 130,
    }))
    const rings = Array.from({ length: 100 }, () => ({
      r: Math.pow(Math.random(), 1.6), start: rnd(0, 6.28), len: rnd(1.8, 6.2),
      speed: rnd(0.05, 0.3), alpha: rnd(0.05, 0.28),
    }))

    const resize = () => {
      const dpr = Math.min(devicePixelRatio || 1, 1.75)
      W = canvas.clientWidth
      H = canvas.clientHeight
      canvas.width = W * dpr
      canvas.height = H * dpr
      glow.width = Math.max(1, W / 8)
      glow.height = Math.max(1, H / 8)
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    }
    const ro = new ResizeObserver(() => { resize(); if (still) draw(4000) })
    ro.observe(canvas)

    const heat = bands.map(() => 0)

    function point(s, v, t, cx, unit) {
      const th = s.phase + s.twist * v - t * 0.55
      const r = radiusAt(v) * unit * s.scale * (1 + 0.025 * Math.sin(v * 9 + s.wobble + t))
      const sway = Math.sin(v * 3 - t * 0.6) * unit * 0.008 + (1 - v) * unit * 0.014
      return [cx + sway + r * Math.cos(th), v * H + r * 0.2 * Math.sin(th), Math.sin(th)]
    }

    function draw(ms) {
      const t = ms / 1000
      const unit = Math.min(H, W * 1.35)
      const cx = W * (W < 768 ? 0.5 : centerX)
      ctx.globalCompositeOperation = 'source-over'
      ctx.clearRect(0, 0, W, H)
      ctx.globalCompositeOperation = 'lighter'

      // soft halo hugging both edges of the funnel
      for (const side of [-1, 1]) {
        for (const [width, alpha] of [[0.09, 0.012], [0.055, 0.016], [0.028, 0.022]]) {
          ctx.strokeStyle = `rgba(215,215,228,${alpha})`
          ctx.lineWidth = unit * width
          ctx.beginPath()
          for (let v = -0.05; v <= BOTTOM - 0.02; v += 0.03) ctx.lineTo(cx + (1 - v) * unit * 0.014 + side * radiusAt(v) * unit * 0.95, v * H)
          ctx.stroke()
        }
      }
      const pool = ctx.createRadialGradient(cx, H * 0.9 * 5, 0, cx, H * 0.9 * 5, unit * 0.3)
      pool.addColorStop(0, 'rgba(220,220,232,0.22)')
      pool.addColorStop(1, 'rgba(220,220,232,0)')
      ctx.save()
      ctx.scale(1, 0.2)
      ctx.fillStyle = pool
      ctx.fillRect(cx - unit * 0.3, H * 4.5 - unit * 0.3, unit * 0.6, unit * 0.6)
      ctx.restore()

      // pool of rings at the base
      const by = H * 0.905
      for (const g of rings) {
        const rx = unit * (0.11 + g.r * 0.56)
        const a0 = g.start + t * g.speed
        ctx.strokeStyle = `rgba(225,225,232,${g.alpha * 1.7 * (1 - g.r * 0.6)})`
        ctx.lineWidth = 0.8
        ctx.beginPath()
        ctx.ellipse(cx, by + g.r * H * 0.015, rx, rx * 0.17, 0, a0, a0 + g.len)
        ctx.stroke()
      }

      // funnel strands: back faces dim, front faces brighter
      const STEPS = 64
      const paths = strands.map((s) => Array.from({ length: STEPS + 1 }, (_, i) => point(s, -0.05 + (i / STEPS) * (BOTTOM + 0.05), t, cx, unit)))
      ctx.lineWidth = 0.75
      paths.forEach((pts, k) => {
        for (const front of [false, true]) {
          ctx.strokeStyle = `rgba(228,228,236,${strands[k].alpha * (front ? 1.35 : 0.45)})`
          ctx.beginPath()
          for (let i = 1; i < pts.length; i++) {
            if ((pts[i][2] > 0) !== front) continue
            ctx.moveTo(pts[i - 1][0], pts[i - 1][1])
            ctx.lineTo(pts[i][0], pts[i][1])
          }
          ctx.stroke()
        }
      })

      // red glow on the hovered step
      bands.forEach((band, b) => {
        heat[b] += ((activeRef.current === b ? 1 : 0) - heat[b]) * (still ? 1 : 0.09)
        if (heat[b] < 0.01) return
        ctx.lineWidth = 1.2
        paths.forEach((pts, k) => {
          for (let i = 1; i < pts.length; i++) {
            const d = (pts[i][1] / H - band) / 0.055
            if (Math.abs(d) > 2) continue
            const a = Math.exp(-d * d) * heat[b] * (0.08 + strands[k].alpha * 1.1)
            ctx.strokeStyle = `rgba(255,55,45,${a})`
            ctx.beginPath()
            ctx.moveTo(pts[i - 1][0], pts[i - 1][1])
            ctx.lineTo(pts[i][0], pts[i][1])
            ctx.stroke()
          }
        })
      })

      // particles
      for (const p of dust) {
        const v = p.waist ? 0.69 + (p.v - 0.5) * 0.09 : (((p.v - t * p.speed * 0.05) % 1) + 1) % 1 * BOTTOM
        const a = p.a + t * p.speed
        const r = radiusAt(v) * unit * p.s
        const x = cx + r * Math.cos(a)
        const y = v * H + r * 0.17 * Math.sin(a)
        const hot = bands.reduce((m, band, b) => Math.max(m, heat[b] * Math.exp(-(((y / H - band) / 0.06) ** 2))), 0)
        const al = 0.2 + 0.5 * Math.abs(Math.sin(t * p.speed * 3 + p.a))
        ctx.fillStyle = hot > 0.25 ? `rgba(255,80,70,${al})` : `rgba(235,235,240,${al})`
        ctx.fillRect(x, y, p.size, p.size)
      }

      // cheap bloom: shrink, then stretch back over itself
      gctx.clearRect(0, 0, glow.width, glow.height)
      gctx.drawImage(canvas, 0, 0, glow.width, glow.height)
      ctx.globalAlpha = 0.95
      ctx.drawImage(glow, 0, 0, W, H)
      ctx.globalAlpha = 1
    }

    resize()
    if (!still) {
      const loop = (ms) => { draw(ms); raf = requestAnimationFrame(loop) }
      raf = requestAnimationFrame(loop)
    } else draw(4000)
    return () => { cancelAnimationFrame(raf); ro.disconnect() }
  }, [bands, centerX])

  return <canvas ref={ref} className="absolute inset-0 h-full w-full" aria-hidden="true" />
}
