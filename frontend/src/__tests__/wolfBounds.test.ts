import { describe, expect, it } from 'vitest'
import { wolfBounds } from '@/utils/wolfBounds'

describe('wolfBounds', () => {
  it('allows one below and one above the canonical floor(N/3) for N=6..15', () => {
    const table: Array<[number, number, number, number]> = [
      [6, 1, 3, 2],
      [7, 1, 3, 2],
      [8, 1, 3, 2],
      [9, 2, 4, 3],
      [10, 2, 4, 3],
      [11, 2, 4, 3],
      [12, 3, 5, 4],
      [15, 4, 6, 5],
    ]
    for (const [n, min, max, def] of table) {
      const b = wolfBounds(n)
      expect(b, `bounds(${n})`).toEqual({ min, max, default: def })
    }
  })
})
