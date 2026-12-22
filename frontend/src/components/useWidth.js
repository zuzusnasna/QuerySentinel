import { useEffect, useRef, useState } from 'react'

/** 요소의 너비를 따라간다. 글자 크기를 유지한 채 그림만 늘이고 줄이기 위해 쓴다. */
export function useWidth(initial) {
  const ref = useRef(null)
  const [width, setWidth] = useState(initial)
  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => setWidth(entry.contentRect.width))
    observer.observe(ref.current)
    return () => observer.disconnect()
  }, [])
  return [ref, width]
}
