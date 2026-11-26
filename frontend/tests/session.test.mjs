import { test } from 'node:test'
import assert from 'node:assert/strict'
import { revokeSession } from '../src/services/session.ts'

test('logout envía POST con bearer y acepta respuesta sin contenido', async () => {
  let calls = 0
  await revokeSession('token-ficticio', async (url, options) => {
    calls++
    assert.equal(url, '/api/auth/logout')
    assert.equal(options.method, 'POST')
    assert.deepEqual(options.headers, { Authorization: 'Bearer token-ficticio' })
    assert.ok(options.signal instanceof AbortSignal)
    return new Response(null, { status: 204 })
  })
  assert.equal(calls, 1)
})

test('no confirma logout cuando el servidor falla', async () => {
  await assert.rejects(revokeSession('token-ficticio', async () => new Response(null, { status: 503 })))
})

test('no confirma logout cuando falla la conexión', async () => {
  await assert.rejects(revokeSession('token-ficticio', async () => { throw new TypeError('Fallo de red simulado') }))
})


test('logout acepta 401 para permitir limpiar la sesión local y volver al login sin error', async () => {
  await assert.doesNotReject(revokeSession('token-ficticio', async () => new Response(null, { status: 401 })))
})

test('logout conserva el error ante 403', async () => {
  await assert.rejects(revokeSession('token-ficticio', async () => new Response(null, { status: 403 })),
    { message: 'No se pudo cerrar la sesión. Inténtalo de nuevo.' })
})
