import { useCallback, useEffect, useRef, useState } from 'react'
import { ask, call, type Mine } from '../live/api'
import { money, S, useStore } from '../live/store'
import { indexOf, WORLDS } from '../worlds'
import { useLoad } from './bits'
import { state } from './Orders'
import { many } from './Ticket'

interface Turn { question: string; steps: string[]; answer: string; problem?: string; done?: { orders: number[]; unknown: number[]; left: number } }

/** The order as the exchange has it, next to what the model says about it. */
function Proof({ id }: { id: number }) {
  const { data: o } = useLoad(() => call<Mine>('GET', `/orders/${id}`), [id])
  if (!o) return <li><b>#{id}</b></li>
  const w = WORLDS[indexOf(o.instrument)]
  return <li><b>#{id}</b><span>{o.side === 'BUY' ? 'Buy' : 'Sell'} {many(o.originalQty, w)} of {w.name.toLowerCase()} {o.limitPrice === null ? 'at the best price' : `at ${money(o.limitPrice)}`}. {state(o)}.</span></li>
}
function Answer({ t, busy }: { t: Turn; busy: boolean }) {
  return (
    <article className="turn">
      <h3>{t.question}</h3>
      {(busy || !t.answer) && !t.problem && <ul className="looking">{(t.steps.length ? t.steps : ['Reading your question']).map((s, i, all) => <li key={i} className={busy && !t.answer && i === all.length - 1 ? 'busy' : ''}>{s}</li>)}</ul>}
      {t.answer && <p className="answer">{t.answer.split(/(#\d+)/).map((p, i) => (i % 2 ? <b key={i}>{p}</b> : p))}</p>}
      {t.problem && <p className="problem" role="alert">{t.problem}</p>}
      {!!t.done?.unknown.length && <p className="problem">The answer names {t.done.unknown.map((n) => `#${n}`).join(' and ')}, but nothing it looked up shows {t.done.unknown.length === 1 ? 'that order' : 'those orders'}. Do not rely on it.</p>}
      {!!t.done?.orders.length && <div className="proof"><p className="soft">What the exchange itself says</p><ul>{t.done.orders.map((n) => <Proof key={n} id={n} />)}</ul></div>}
    </article>
  )
}
function Sheet({ asking }: { asking: { question: string } }) {
  const place = useStore((s) => s.place), open = useStore((s) => s.open), room = place.page === 'room' ? WORLDS[indexOf(place.symbol)] : null
  const [turns, setTurns] = useState<Turn[]>([]), [text, setText] = useState(''), [busy, setBusy] = useState(false), stop = useRef<AbortController>(null), end = useRef<HTMLDivElement>(null), input = useRef<HTMLInputElement>(null), before = useRef<Turn[]>([])
  before.current = turns
  const put = useCallback(async (question: string) => {
    stop.current?.abort()
    const c = (stop.current = new AbortController()), change = (f: (t: Turn) => Turn) => { if (!c.signal.aborted) setTurns((all) => [...all.slice(0, -1), f(all.at(-1)!)]) }
    const earlier = before.current.filter((t) => t.answer && !t.problem).slice(-4).map((t) => ({ question: t.question, answer: t.answer.slice(0, 4000) })), p = S().place
    setText(''); setBusy(true); setTurns((all) => [...all, { question, steps: [], answer: '' }])
    try {
      await ask({ question, room: p.page === 'room' ? p.symbol : undefined, before: earlier }, (s) => change((t) => (s.event === 'done' ? { ...t, done: s } : s.event === 'step' ? { ...t, steps: [...t.steps, s.text] } : s.event === 'text' ? { ...t, answer: t.answer + s.text } : { ...t, problem: s.text })), c.signal)
      change((t) => (t.done || t.problem ? t : { ...t, problem: 'The answer broke off. Ask again.' }))
    } catch (e) { change((t) => ({ ...t, problem: (e as Error).message })) } finally { if (stop.current === c) setBusy(false) }
  }, [])
  useEffect(() => { if (asking.question) void put(asking.question); else input.current?.focus() }, [asking, put])
  useEffect(() => () => stop.current?.abort(), [])
  useEffect(() => { void end.current?.scrollIntoView({ block: 'end' }) }, [turns]) // in braces: Chrome returns a promise here, and React would call it
  const left = turns.findLast((t) => t.done)?.done?.left, waiting = open.find((o) => !room || o.instrument === room.symbol)
  const starters = [waiting && `Why does my order #${waiting.id} still wait?`, room ? `What would 50 ${room.units} of ${room.name.toLowerCase()} cost me right now?` : 'Which material moved the most today?', 'How am I doing so far?'].filter((x) => !!x) as string[]
  return (
    <section className="ask" role="dialog" aria-label="Ask the clerk" onKeyDown={(e) => { if (e.key === 'Escape') S().set({ asking: null }); e.stopPropagation() }}>
      <header><h2>Ask the clerk</h2><button className="plain" onClick={() => S().set({ asking: null })}>Close</button></header>
      <div className="talk" aria-live="polite" aria-busy={busy}>
        {!turns.length && <div className="starters">{starters.map((q) => <button key={q} onClick={() => void put(q)}>{q}</button>)}</div>}
        {turns.map((t, i) => <Answer key={i} t={t} busy={busy && i === turns.length - 1} />)}
        <div ref={end} />
      </div>
      <form onSubmit={(e) => { e.preventDefault(); if (text.trim() && !busy) void put(text.trim()) }}>
        <input ref={input} aria-label="Your question" placeholder="Your question" maxLength={500} value={text} onChange={(e) => setText(e.target.value)} /><button className="button" disabled={busy || !text.trim()}>Ask</button>
        <p>{left !== undefined && left < 6 ? `${left === 0 ? 'No questions' : left === 1 ? 'One question' : `${left} questions`} left today. ` : ''}The clerk is an AI and can be wrong. It only looks, it never trades. Your question and what it looks up go to Anthropic.</p>
      </form>
    </section>
  )
}
export function Ask() {
  const asking = useStore((s) => s.asking), who = useStore((s) => s.who)
  return asking && who ? <Sheet asking={asking} /> : null
}
