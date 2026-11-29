// Video promocional de la landing: qué hacer cuando la sección entra o sale de la pantalla.
// Función pura para poder probarla con node --test (src/components/landing/VideoPromo.jsx la usa).

/**
 * @param {object} estado
 * @param {boolean} estado.visible           La sección está en pantalla (IntersectionObserver).
 * @param {boolean} estado.reproduciendo     El video se está reproduciendo ahora.
 * @param {boolean} estado.menosMovimiento   El sistema pide reducir el movimiento.
 * @param {boolean} estado.pausadoPorUsuario La persona lo pausó con el botón.
 * @returns {'reproducir' | 'pausar' | null}
 */
export function accionPorVisibilidad({ visible, reproduciendo, menosMovimiento, pausadoPorUsuario }) {
  // Al salir de la pantalla siempre se pausa, también si lo inició la persona.
  if (!visible) return reproduciendo ? 'pausar' : null
  if (reproduciendo) return null
  // Con movimiento reducido nunca arranca solo, y una pausa de la persona se respeta.
  if (menosMovimiento || pausadoPorUsuario) return null
  return 'reproducir'
}

/** Texto del botón propio (es también su nombre accesible). */
export function textoBotonVideo(reproduciendo) {
  return reproduciendo ? 'Pausar video' : 'Reproducir video'
}
