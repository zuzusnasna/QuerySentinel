import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import CabinetStage from '../cabinet/CabinetStage.jsx'
import { describeCabinets, describeDrawer } from '../cabinet/describe.js'
import { drawersOf, homeTable } from '../cabinet/model.js'
import Pager from '../cabinet/Pager.jsx'
import { useIndexes, usePages } from '../cabinet/useCabinets.js'
import { formatCount, formatMs } from '../format.js'
import { STATES } from '../states.js'
import { ErrorMessage } from './Feedback.jsx'

const SHOWN = 8
const DEPTH = 0.62

/** 테이블마다 캐비닛과, 그 테이블을 읽는 감시 쿼리를 아래위로 놓는다. queries는 심한 것부터, slow는 그 가운데 느려진 것 */
export default function IndexCabinets({ queries, slow, children }) {
  const indexes = useIndexes()
  const navigate = useNavigate()
  const [pointed, setPointed] = useState(null)
  const urgent = slow.map(({ name }) => name)
  const { cabinets, shown, ...paging } = usePages(indexes.data ?? [], urgent)
  const worst = urgent[0]
  const homes = new Map(queries.map((query) => [query.id, homeTable(cabinets, query.name)]))
  const lead = pointed ?? worst
  const open = Object.fromEntries(Object.keys(lead ? drawersOf(shown, lead) : {}).map((key) => [key, DEPTH]))
  const focus = Math.max(0, shown.findIndex(({ table }) => table === homeTable(cabinets, worst)))
  const point = (name) => ({ onPointerEnter: () => setPointed(name), onPointerLeave: () => setPointed(null), onFocus: () => setPointed(name), onBlur: () => setPointed(null) })

  function pick({ usedBy }) {
    const query = queries.find(({ name }) => usedBy.includes(name))
    navigate(query ? `/queries/${query.id}` : '/indexes')
  }

  if (shown.length === 0) return <div className="stage plain">{children}<ErrorMessage error={indexes.error} onRetry={indexes.refetch} /></div>
  return (
    <>
      <CabinetStage cabinets={shown} open={open} focus={focus} label={describeCabinets(shown)} describe={describeDrawer} onPick={pick}>
        {children}
      </CabinetStage>
      <div className="cols">
        {shown.map(({ table, rows, drawers, hiddenCount }) => {
          const own = queries.filter(({ id }) => homes.get(id) === table)
          return (
            <section key={table} aria-label={table}>
              <h2>{table}<span>{formatCount(rows)}행</span></h2>
              {drawers.filter(({ gone }) => gone).map(({ name }) => <p key={name} className="fail">사라진 인덱스 {name}</p>)}
              {own.length === 0 && <p className="muted">감시 쿼리가 없습니다.</p>}
              <ul>
                {own.slice(0, SHOWN).map((query) => <Reader key={query.id} query={query} {...point(query.name)} />)}
              </ul>
              {own.length > SHOWN && <p className="muted">외 {own.length - SHOWN}개는 아래 표에 있습니다.</p>}
              {hiddenCount > 0 && <p className="muted"><Link to="/indexes">인덱스 {hiddenCount}개 더 보기</Link></p>}
            </section>
          )
        })}
      </div>
      <Pager {...paging} />
    </>
  )
}

function Reader({ query: { id, name, state, checkedAt, history, baselineMs }, ...point }) {
  const { label, tone } = STATES[state]
  const ms = (checkedAt ? history.at(-1)?.execTimeMs : null) ?? baselineMs
  return (
    <li>
      <Link to={`/queries/${id}`} {...point}>
        <span className={tone === 'fail' ? 'fail' : undefined}>{name}</span>
        <span className={`number ${tone === 'fail' ? 'fail' : ''}`}>{state !== 'OK' && `${label} `}{ms != null && formatMs(ms)}</span>
      </Link>
    </li>
  )
}
