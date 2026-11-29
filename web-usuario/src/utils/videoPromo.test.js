// Pruebas del video promocional de la landing: npm test
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { accionPorVisibilidad, textoBotonVideo } from './videoPromo.js'

const base = { visible: true, reproduciendo: false, menosMovimiento: false, pausadoPorUsuario: false }

test('accionPorVisibilidad: arranca cuando la sección entra en pantalla', () => {
  assert.equal(accionPorVisibilidad(base), 'reproducir')
})

test('accionPorVisibilidad: se pausa al salir de la pantalla', () => {
  assert.equal(accionPorVisibilidad({ ...base, visible: false, reproduciendo: true }), 'pausar')
  // Con movimiento reducido también, si la persona lo había iniciado
  assert.equal(accionPorVisibilidad({ ...base, visible: false, reproduciendo: true, menosMovimiento: true }), 'pausar')
})

test('accionPorVisibilidad: no hace nada si ya está en el estado correcto', () => {
  assert.equal(accionPorVisibilidad({ ...base, reproduciendo: true }), null)
  assert.equal(accionPorVisibilidad({ ...base, visible: false }), null)
})

test('accionPorVisibilidad: con prefers-reduced-motion nunca arranca solo', () => {
  assert.equal(accionPorVisibilidad({ ...base, menosMovimiento: true }), null)
})

test('accionPorVisibilidad: respeta la pausa de la persona al volver a la sección', () => {
  assert.equal(accionPorVisibilidad({ ...base, pausadoPorUsuario: true }), null)
})

test('textoBotonVideo: el nombre del botón dice lo que hará', () => {
  assert.equal(textoBotonVideo(true), 'Pausar video')
  assert.equal(textoBotonVideo(false), 'Reproducir video')
})
