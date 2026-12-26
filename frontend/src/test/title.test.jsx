import { waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { renderApp } from './renderApp.jsx'

describe('문서 제목', () => {
  it('화면마다 다르다', async () => {
    renderApp('/queries/import', {})
    await waitFor(() => expect(document.title).toBe('느린 쿼리 가져오기 - QuerySentinel'))
  })
})
