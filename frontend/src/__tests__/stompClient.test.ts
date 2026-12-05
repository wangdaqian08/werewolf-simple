import { afterEach, describe, expect, it } from 'vitest'
import { createStompClient, disconnectStomp } from '@/services/stompClient'

describe('createStompClient connects with a native WebSocket on the same host', () => {
  const setUrl = (url: string) =>
    (window as unknown as { happyDOM: { setURL(u: string): void } }).happyDOM.setURL(url)

  afterEach(() => {
    disconnectStomp()
    setUrl('http://localhost:3000/')
  })

  it('uses wss://<host>/ws/websocket on an https page', () => {
    setUrl('https://youplay123.online/game/7')
    const client = createStompClient('tok')
    expect(client.brokerURL).toBe('wss://youplay123.online/ws/websocket')
    expect(client.webSocketFactory).toBeUndefined()
    expect(client.connectHeaders).toEqual({ Authorization: 'Bearer tok' })
  })

  it('uses ws://<host>/ws/websocket on an http page (vite dev proxy)', () => {
    setUrl('http://localhost:5173/room/1')
    expect(createStompClient('tok').brokerURL).toBe('ws://localhost:5173/ws/websocket')
  })
})
