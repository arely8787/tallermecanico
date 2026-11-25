import { test } from 'node:test'
import assert from 'node:assert/strict'
import { consumeRecoveryToken } from '../src/utils/recoveryLink.ts'

test('consume el fragmento y lo retira del historial sin persistir el token', () => {
  const token = 'a'.repeat(43)
  const replacements = []
  const result = consumeRecoveryToken(
    { hash: `#resetToken=${token}`, pathname: '/taller/', search: '?lang=es' },
    { state: null, replaceState: (...args) => replacements.push(args) },
  )
  assert.equal(result, token)
  assert.deepEqual(replacements, [[null, '', '/taller/?lang=es']])
})

test('retira también los fragmentos con token inválido', () => {
  let removed = false
  assert.equal(consumeRecoveryToken(
    { hash: '#resetToken=invalido', pathname: '/', search: '' },
    { state: null, replaceState: () => { removed = true } },
  ), '')
  assert.equal(removed, true)
})

test('una navegación sin recuperación no modifica el historial', () => {
  assert.equal(consumeRecoveryToken(
    { hash: '#otro', pathname: '/', search: '' },
    { state: null, replaceState: () => assert.fail('No debe cambiar la URL') },
  ), null)
})
