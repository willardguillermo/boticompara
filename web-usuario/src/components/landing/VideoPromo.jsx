import { useEffect, useRef, useState } from 'react'
import Icono from '../Icono.jsx'
import useMenosMovimiento from '../../hooks/useMenosMovimiento.js'
import { accionPorVisibilidad, textoBotonVideo } from '../../utils/videoPromo.js'

// Video promocional de la landing (public/video/). No tiene audio.
// Arranca solo cuando el marco está a la vista y se pausa al salir (IntersectionObserver).
// Con prefers-reduced-motion no arranca solo: se ve el poster y el botón "Reproducir video".
// Sin controles nativos: un solo botón propio de pausa y play.

const DESCRIPCION =
  'Video promocional de BotiCompara, sin sonido: el mapa de la app con el precio de cada botica cercana, ' +
  'la reserva con un código para recoger, la revisión de boticas por el administrador y el logo de BotiCompara.'

export default function VideoPromo() {
  const marcoRef = useRef(null)
  const videoRef = useRef(null)
  const pausadoPorUsuario = useRef(false)
  const [reproduciendo, setReproduciendo] = useState(false)
  const menosMovimiento = useMenosMovimiento()

  useEffect(() => {
    const marco = marcoRef.current
    const video = videoRef.current
    if (!marco || !video) return undefined
    video.muted = true
    // Si el sistema pasa a movimiento reducido mientras se reproduce, se detiene.
    if (menosMovimiento) video.pause()
    // Sin IntersectionObserver no arranca solo: queda el poster con el botón.
    if (typeof IntersectionObserver === 'undefined') return undefined

    const observador = new IntersectionObserver(
      ([entrada]) => {
        const accion = accionPorVisibilidad({
          visible: entrada.isIntersecting,
          reproduciendo: !video.paused,
          menosMovimiento,
          pausadoPorUsuario: pausadoPorUsuario.current,
        })
        if (accion === 'pausar') video.pause()
        // Si el navegador bloquea el inicio automático, queda el poster con el botón.
        if (accion === 'reproducir') video.play()?.catch(() => {})
      },
      { threshold: 0.5 },
    )
    observador.observe(marco)
    return () => observador.disconnect()
  }, [menosMovimiento])

  function alternar() {
    const video = videoRef.current
    if (!video) return
    if (video.paused) {
      pausadoPorUsuario.current = false
      video.play()?.catch(() => {})
    } else {
      pausadoPorUsuario.current = true
      video.pause()
    }
  }

  const texto = textoBotonVideo(reproduciendo)

  return (
    // El estado va en data-reproduciendo y no en className: useRevelar agrega "revelado" al className desde
    // fuera de React, y cambiarlo aquí la borraría y el marco quedaría oculto.
    <div ref={marcoRef} className="lp-video-marco revelar" data-reproduciendo={reproduciendo}>
      <video
        ref={videoRef}
        className="lp-video"
        src="/video/boticompara-promo-web.mp4"
        poster="/video/boticompara-promo-poster.jpg"
        width="1280"
        height="720"
        muted
        loop
        playsInline
        preload="none"
        aria-label={DESCRIPCION}
        onPlay={() => setReproduciendo(true)}
        onPause={() => setReproduciendo(false)}
      />
      <button type="button" className="lp-video-boton" onClick={alternar}>
        <Icono nombre={reproduciendo ? 'pausa' : 'play'} />
        <span className={reproduciendo ? 'sr-only' : undefined}>{texto}</span>
      </button>
    </div>
  )
}
