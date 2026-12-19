import { beforeEach, describe, expect, it, vi } from 'vitest'
import { roomService } from '@/services/roomService'

vi.mock('@/services/http', () => ({
  default: {
    get: vi.fn(),
    post: vi.fn().mockResolvedValue({ data: { success: true } }),
  },
}))

import http from '@/services/http'

const mockedHttp = http as unknown as {
  get: ReturnType<typeof vi.fn>
  post: ReturnType<typeof vi.fn>
}

/**
 * Wire-format contracts for the perk endpoints. roomId is coerced to Number
 * (the backend DTO is Int); perkCode is passed through. If the shape drifts,
 * these fail before a live request reaches the backend.
 */
describe('roomService perk endpoints', () => {
  beforeEach(() => {
    mockedHttp.get.mockReset()
    mockedHttp.post.mockReset()
    mockedHttp.post.mockResolvedValue({ data: { success: true } })
  })

  it('getPerks GETs /perks and returns the catalog', async () => {
    const catalog = [
      {
        perkCode: 'NIGHT1_IMMUNITY',
        name: 'First Night Immunity',
        description: 'Safe night 1',
        priceCredits: 30,
      },
    ]
    mockedHttp.get.mockResolvedValueOnce({ data: catalog })

    const result = await roomService.getPerks()

    expect(mockedHttp.get).toHaveBeenCalledWith('/perks')
    expect(result).toEqual(catalog)
  })

  it('buyPerk POSTs /room/perk/buy with numeric roomId and the request id, and returns my cards', async () => {
    const cards = { owned: { NIGHT1_IMMUNITY: 1 }, chosen: [] }
    mockedHttp.post.mockResolvedValueOnce({ data: cards })
    expect(await roomService.buyPerk('42', 'NIGHT1_IMMUNITY', 'req-1')).toEqual(cards)
    expect(mockedHttp.post).toHaveBeenCalledWith(
      '/room/perk/buy',
      { roomId: 42, perkCode: 'NIGHT1_IMMUNITY', requestId: 'req-1' },
      { timeout: 15000 }, // gives up early: the room resends once, then says it is unconfirmed
    )
  })

  it('choosePerks POSTs /room/perk/choose with numeric roomId and the codes', async () => {
    const cards = { owned: {}, chosen: ['NIGHT1_IMMUNITY'] }
    mockedHttp.post.mockResolvedValueOnce({ data: cards })
    expect(await roomService.choosePerks('7', ['NIGHT1_IMMUNITY'])).toEqual(cards)
    expect(mockedHttp.post).toHaveBeenCalledWith('/room/perk/choose', {
      roomId: 7,
      perkCodes: ['NIGHT1_IMMUNITY'],
    })
  })

  it('getPerkInventory GETs /perks/inventory with a numeric roomId, or none', async () => {
    const cards = { owned: { NIGHT1_CHECK_IMMUNITY: 2 }, chosen: [] }
    mockedHttp.get.mockResolvedValue({ data: cards })
    expect(await roomService.getPerkInventory('7')).toEqual(cards)
    expect(mockedHttp.get).toHaveBeenCalledWith('/perks/inventory', { params: { roomId: 7 } })
    await roomService.getPerkInventory()
    expect(mockedHttp.get).toHaveBeenLastCalledWith('/perks/inventory', { params: {} })
  })

  it('getRolePick GETs /room/{id}/role-pick', async () => {
    const v = {
      choice: null,
      frozenCredits: 0,
      prices: {},
      seats: { WOLF: 1, GOD: 1, VILLAGER: 1 },
    }
    mockedHttp.get.mockResolvedValueOnce({ data: v })
    expect(await roomService.getRolePick('42')).toEqual(v)
    expect(mockedHttp.get).toHaveBeenCalledWith('/room/42/role-pick')
  })

  it('chooseRolePick POSTs /room/role-pick with numeric roomId and choice', async () => {
    mockedHttp.post.mockResolvedValueOnce({ data: { choice: 'GOD' } })
    expect(await roomService.chooseRolePick('42', 'GOD')).toEqual({ choice: 'GOD' })
    expect(mockedHttp.post).toHaveBeenCalledWith('/room/role-pick', { roomId: 42, choice: 'GOD' })
  })
})
