import { describe, expect, it } from 'vitest'
import { querysentinelTheme } from '../querysentinel.js'
import { theme } from '../theme.js'

describe('테마', () => {
  it('빌드한 테마가 theme.js와 같다(다르면 npm run theme)', () => {
    expect(querysentinelTheme.tokens).toMatchObject(theme.tokens)
  })
})
