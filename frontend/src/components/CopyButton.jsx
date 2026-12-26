import { useState } from 'react'
import Icon from './Icon.jsx'
import Button from './Button.jsx'

export default function CopyButton({ text, label = '복사', name, variant = 'ghost' }) {
  const [result, setResult] = useState(null)

  async function copy() {
    try {
      await navigator.clipboard.writeText(text)
      setResult('복사됨')
    } catch {
      setResult('복사 실패')
    }
    setTimeout(() => setResult(null), 1500)
  }

  return (
    <Button variant={variant} size={variant === 'ghost' ? 'sm' : 'md'} onClick={copy} label={result ?? name ?? label}
      icon={<Icon name={result === '복사됨' ? 'check' : 'copy'} />}>{result ?? label}</Button>
  )
}
