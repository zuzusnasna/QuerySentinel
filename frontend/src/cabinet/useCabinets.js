import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { toCabinets, toPages } from './model.js'

export const useIndexes = (enabled = true) => useQuery({ queryKey: ['indexes'], queryFn: api.indexes, enabled })

/** 캐비닛을 네 개씩 나누고 지금 볼 묶음을 고른다. target 테이블이 바뀌면 그 테이블이 있는 묶음으로 간다. */
export function usePages(tables, urgent, target) {
  const cabinets = toCabinets(tables, urgent)
  const pages = toPages(cabinets)
  const [turned, setTurned] = useState({ target, page: null })
  const own = Math.max(0, pages.findIndex((page) => page.some(({ table }) => table === target)))
  const page = turned.target === target && turned.page !== null ? Math.min(turned.page, pages.length - 1) : own
  return { cabinets, page, pages, shown: pages[page] ?? [], turn: (next) => setTurned({ target, page: next }) }
}
