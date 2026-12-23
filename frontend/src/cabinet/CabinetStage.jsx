import { useEffect, useRef, useState } from 'react'
import { cabinetHeight } from './size.js'

const WIDE = '(min-width: 861px)'
const query = (text) => window.matchMedia?.(text)
const isDark = () => {
  const { theme } = document.documentElement.dataset
  return theme ? theme === 'dark' : Boolean(query('(prefers-color-scheme: dark)')?.matches)
}

/** 3D를 그릴 수 있는 브라우저인지. 그리지 못하면 그림만 빠지고 글과 목록은 그대로 보인다. */
const supported = () => typeof WebGL2RenderingContext !== 'undefined'

/**
 * 테이블은 캐비닛, 인덱스는 서랍으로 보여준다. 사라진 인덱스는 빈 자리로 남는다.
 * cabinets는 네 개까지. label은 그림을 볼 수 없는 사람에게 읽어 줄 설명이다.
 */
export default function CabinetStage({ cabinets, tickets = [], open = {}, focus = 0, close = false, inserted = null, reading = null, label, describe, onPick, children }) {
  const canvas = useRef(null)
  const scene = useRef(null)
  const view = useRef({})
  const [failed, setFailed] = useState(!supported())
  const [tip, setTip] = useState(null)
  // 서랍 구성이 바뀔 때만 장면을 새로 만든다
  const shape = JSON.stringify([cabinets.map(({ table, drawers }) => [table, drawers.map(({ name, columns, gone }) => [name, columns, gone])]), tickets])
  const latest = JSON.stringify({ open, focus, close, inserted, reading })

  useEffect(() => {
    view.current = JSON.parse(latest)
    scene.current?.update(view.current)
  }, [latest])

  useEffect(() => {
    if (failed) return undefined
    let stopped = false
    let release = () => {}
    async function start() {
      const [{ createScene }] = await Promise.all([
        import('./scene.js'),
        document.fonts.load('700 40px "Nanum Gothic Coding"', 'idx'), document.fonts.load('400 32px "Nanum Gothic Coding"', 'idx'),
        document.fonts.load('700 56px "Gothic A1"', '1'),
      ])
      if (stopped) return
      const node = canvas.current
      const [shapes, tags] = JSON.parse(shape)
      const made = createScene(node, shapes.map(([table, drawers]) => ({
        table, drawers: drawers.map(([name, columns, gone]) => ({ key: `${table}.${name}`, name, columns, gone })),
      })), tags)
      scene.current = made
      const still = query('(prefers-reduced-motion: reduce)')
      const dark = query('(prefers-color-scheme: dark)')
      const restyle = () => made.update({ dark: isDark(), still: Boolean(still?.matches) })
      const fit = () => made.resize(query(WIDE)?.matches ? node.parentElement.clientWidth - 2 * parseFloat(getComputedStyle(node.parentElement).getPropertyValue('padding-left')) + 24 : 0)
      const size = new ResizeObserver(fit)
      const theme = new MutationObserver(restyle)
      size.observe(node)
      theme.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
      still?.addEventListener('change', restyle)
      dark?.addEventListener('change', restyle)
      release = () => {
        size.disconnect()
        theme.disconnect()
        still?.removeEventListener('change', restyle)
        dark?.removeEventListener('change', restyle)
        made.dispose()
        scene.current = null
      }
      made.update(view.current)
      restyle()
      fit()
    }
    start().catch(() => !stopped && setFailed(true))
    return () => {
      stopped = true
      release()
    }
  }, [shape, failed])

  const find = (event) => {
    const hit = scene.current?.at(event.clientX, event.clientY)
    return hit ? cabinets.flatMap(({ drawers }) => drawers).find(({ key }) => key === hit.key) ?? null : null
  }

  function hover(event) {
    if (event.pointerType === 'touch') return
    const drawer = find(event)
    scene.current?.hover(drawer && scene.current.at(event.clientX, event.clientY))
    canvas.current.classList.toggle('pointing', Boolean(drawer && onPick))
    setTip(drawer && { text: describe(drawer), x: Math.min(event.clientX + 14, window.innerWidth - 316), y: event.clientY + 16 })
  }

  function leave() {
    scene.current?.hover(null)
    setTip(null)
  }

  const heights = cabinets.map(({ drawers }) => cabinetHeight(drawers.length))
  const size = { '--tall': Math.max(...heights), '--left-tall': Math.max(...heights.slice(0, 2)), '--focus-tall': heights[focus] ?? 1 }
  return (
    <div className={`stage ${close ? 'close' : ''} ${failed ? 'plain' : ''}`} style={size}>
      {children}
      {!failed && <canvas ref={canvas} role="img" aria-label={label} onPointerMove={hover} onPointerLeave={leave}
        onClick={(event) => {
          const drawer = find(event)
          if (drawer) onPick?.(drawer)
        }} />}
      {tip && <p className="stage-tip" aria-hidden="true" style={{ left: tip.x, top: tip.y }}>{tip.text}</p>}
    </div>
  )
}
