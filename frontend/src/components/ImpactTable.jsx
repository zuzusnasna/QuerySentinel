import { Link } from 'react-router'
import { formatCount, formatMs } from '../format.js'
import StateBadge from './StateBadge.jsx'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'

/** 샌드박스를 바꾸기 전후에 감시 쿼리가 어떻게 달라졌는지 보여준다. */
export default function ImpactTable({ impacts, caption }) {
  return (
    <Table className="stack">
        <caption>{caption}</caption>
        <TableHeader>
          <TableRow>
            <TableHeaderCell scope="col">쿼리</TableHeaderCell>
            <TableHeaderCell scope="col">판정</TableHeaderCell>
            <TableHeaderCell scope="col" className="number">시간</TableHeaderCell>
            <TableHeaderCell scope="col" className="number">조회 행</TableHeaderCell>
          </TableRow>
        </TableHeader>
        <TableBody>
          {impacts.map((impact) => (
            <TableRow key={impact.queryId}>
              <TableCell data-label="쿼리">
                <div>
                  <Link className="name" to={`/queries/${impact.queryId}`}>{impact.name}</Link>
                  {impact.reasons?.map((reason) => <p key={reason} className="muted">{reason}</p>)}
                </div>
              </TableCell>
              <TableCell data-label="판정"><StateBadge state={impact.status} /></TableCell>
              <TableCell data-label="시간" className="number">{formatMs(impact.beforeMs)} → {formatMs(impact.afterMs)}</TableCell>
              <TableCell data-label="조회 행" className="number">{formatCount(impact.beforeRows)} → {formatCount(impact.afterRows)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
  )
}
