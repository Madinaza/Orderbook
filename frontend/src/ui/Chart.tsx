import { useEffect, useMemo, useState, type PointerEvent } from 'react'
import { call, type Bar } from '../live/api'
import { money, useStore } from '../live/store'
import { when } from './bits'

const SIZE = 25, COUNT = 44, H = 150, VOL = 30
/** Each bar holds 25 trades. Hollow bars went up, full ones went down. */
export function Chart({ symbol }: { symbol: string }) {
  const [bars, setBars] = useState<Bar[] | null>(null), [at, setAt] = useState<number | null>(null), newest = useStore((s) => s.views[symbol]?.trades[0]?.id)
  const slow = newest === undefined ? 0 : Math.floor(newest / 5)
  useEffect(() => { let on = true; call<Bar[]>('GET', `/bars/${symbol}?size=${SIZE}&count=${COUNT}`).then((b) => on && setBars(b), () => {}); return () => { on = false } }, [symbol, slow])
  const g = useMemo(() => {
    if (!bars?.length) return null
    const hi = Math.max(...bars.map((b) => b.high)), lo = Math.min(...bars.map((b) => b.low)), pad = (hi - lo || 1) * 0.06, top = hi + pad, bottom = lo - pad, most = Math.max(...bars.map((b) => b.volume))
    return { hi, lo, y: (v: number) => ((top - v) / (top - bottom)) * H, v: (n: number) => (n / most) * VOL }
  }, [bars])
  if (!bars || !g) return <div className="chart empty">{bars ? 'The chart starts with the first trades.' : ''}</div>
  const pitch = 100 / COUNT, x = (i: number) => (i + COUNT - bars.length + 0.5) * pitch, last = bars.at(-1)!, b = at === null ? null : bars[at]
  const move = (e: PointerEvent<SVGSVGElement>) => { const r = e.currentTarget.getBoundingClientRect(), i = Math.floor(((e.clientX - r.x) / r.width) * COUNT) - (COUNT - bars.length); setAt(i >= 0 && i < bars.length ? i : null) }
  return (
    <figure className="chart">
      <figcaption>{b ? <>{when(b.from)} to {when(b.to)}: opened {money(b.open)}, high {money(b.high)}, low {money(b.low)}, closed {money(b.close)}</> : <>Prices, {SIZE} trades in each bar</>}</figcaption>
      <div className="plot">
        <svg viewBox={`0 0 100 ${H + VOL + 6}`} preserveAspectRatio="none" onPointerMove={move} onPointerLeave={() => setAt(null)} role="img" aria-label={`Price chart. Highest ${money(g.hi)}, lowest ${money(g.lo)}, now ${money(last.close)}.`}>
          <line className="nowline" x1="0" x2="100" y1={g.y(last.close)} y2={g.y(last.close)} />
          {bars.map((q, i) => {
            const up = q.close >= q.open, a = g.y(Math.max(q.open, q.close)), h = Math.max(1.5, Math.abs(g.y(q.open) - g.y(q.close)))
            return (
              <g key={q.firstTrade} className={at !== null && at !== i ? 'dim' : undefined}>
                <line x1={x(i)} x2={x(i)} y1={g.y(q.high)} y2={a} /><line x1={x(i)} x2={x(i)} y1={a + h} y2={g.y(q.low)} />
                <rect className={up ? 'up' : 'down'} x={x(i) - pitch * 0.34} width={pitch * 0.68} y={a} height={h} />
                <rect className="volume" x={x(i) - pitch * 0.34} width={pitch * 0.68} y={H + 6 + VOL - g.v(q.volume)} height={g.v(q.volume)} />
              </g>
            )
          })}
        </svg>
        <div className="scale" aria-hidden><span style={{ top: g.y(g.hi) }}>{money(g.hi)}</span><span style={{ top: g.y(g.lo) }}>{money(g.lo)}</span><b style={{ top: Math.min(H - 20, Math.max(16, g.y(last.close))) }}>{money(last.close)}</b></div>
      </div>
    </figure>
  )
}
