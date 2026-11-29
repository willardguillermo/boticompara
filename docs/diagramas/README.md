# Diagramas de BotiCompara

Diagramas de la entrega final: arquitectura, modelo entidad-relación (MER), cronograma (Gantt) y burndown de los
sprints 1 y 3. Cada uno está como **imagen** (la misma del informe) y, los tres primeros, también en **Mermaid**, que
GitHub dibuja directamente y se puede corregir como texto.

Cómo desplegar lo que muestran estos diagramas: [`docs/despliegue/README.md`](../despliegue/README.md).

| Diagrama | Imagen | Mermaid |
|---|---|---|
| Arquitectura | [`arquitectura.png`](arquitectura.png) | [Sección 1](#1-arquitectura) |
| MER | [`mer.png`](mer.png) | [Sección 2](#2-modelo-entidad-relación-mer) |
| Gantt | [`gantt.png`](gantt.png) | [Sección 3](#3-cronograma-gantt) |
| Burndown Sprint 1 y Sprint 3 | [`burndown-sprint1.png`](burndown-sprint1.png), [`burndown-sprint3.png`](burndown-sprint3.png) | — |

---

## 1. Arquitectura

![Diagrama de arquitectura de BotiCompara](arquitectura.png)

Tres tipos de usuario, tres clientes y **una sola base de datos**:

- **Comprador → app Android** (Kotlin + Jetpack Compose, se instala como APK). Inicia sesión con correo o con Google
  (Firebase Authentication) y muestra las boticas en Google Maps (Maps SDK).
- **Dueño de botica → web** (React 19 + Vite) publicada en **Vercel**. Incluye la landing del proyecto.
- La app y la web hablan **solo** con la **API REST** (Spring Boot 3.5, Java 17), que corre en un contenedor **Docker en
  Render**. Las peticiones van por HTTPS con un JWT y pasan por **Cloudflare**, que pone la IP real del cliente en
  `CF-Connecting-IP` (la API la usa para los límites de intentos).
- **Administrador → panel Django 5.2**, que se ejecuta en **local** y se conecta directo a la base con SQL (modelos
  `managed = False`): no usa la API.
- **Supabase**: PostgreSQL 17 con RLS en todas las tablas (solo entra el rol `boticompara_app`) y Storage con el bucket
  **privado** `licencias`.
- **Servicios externos de la API:** Google **Gemini** (asistente con IA), **Decolecta** (consulta del RUC en SUNAT),
  **Resend** (correos por SMTP) y **Firebase Admin** (verifica el token de Google).
- **cron-job.org** llama a `GET /api/salud` cada 10 minutos para que el plan gratis de Render no se duerma.

```mermaid
flowchart TB
    admin([Administrador])
    comprador([Comprador])
    dueno([Dueño de botica])

    subgraph clientes [Clientes]
        django["Panel de administración<br/>Django 5.2 · local"]
        app["App Android (APK)<br/>Kotlin + Jetpack Compose"]
        web["Web del dueño y landing<br/>React 19 + Vite · Vercel"]
    end

    subgraph google_app [Servicios de la app]
        fbauth["Firebase Authentication<br/>(login con Google)"]
        maps["Google Maps SDK"]
    end

    cf["Cloudflare<br/>HTTPS · IP real del cliente"]
    api["API REST · Spring Boot 3.5 (Java 17)<br/>JWT · Docker en Render"]
    cron["cron-job.org<br/>GET /api/salud cada 10 min"]

    subgraph supabase [Supabase]
        pg[("PostgreSQL 17<br/>RLS · rol boticompara_app")]
        storage[("Storage<br/>bucket privado licencias")]
    end

    subgraph externos [Servicios externos de la API]
        gemini["Google Gemini<br/>(asistente con IA)"]
        decolecta["Decolecta<br/>(RUC en SUNAT)"]
        resend["Resend<br/>(correos SMTP)"]
        fbadmin["Firebase Admin<br/>(verifica el token de Google)"]
    end

    admin --> django
    comprador --> app
    dueno --> web

    app -.-> fbauth
    app -.-> maps
    app -- "HTTPS + JWT" --> cf
    web -- "HTTPS + JWT" --> cf
    cf --> api
    cron -.-> api

    api -- JDBC --> pg
    api -- "subir licencia" --> storage
    api --> gemini
    api --> decolecta
    api --> resend
    api --> fbadmin

    django -- "SQL directo<br/>(managed = False)" --> pg
    django -- "URL firmada de la licencia" --> storage
    django -- "correo de aprobación o rechazo" --> resend
```

---

## 2. Modelo entidad-relación (MER)

![Modelo entidad-relación de BotiCompara](mer.png)

La imagen resume las columnas principales. La versión Mermaid de abajo tiene **las 19 tablas con todas sus columnas**,
copiadas de [`database/schema.sql`](../../database/schema.sql), que ya incluye lo que agregaron las migraciones
[`v2`](../../database/v2_segunda_mitad.sql) a [`v9`](../../database/v9_verificacion_correo.sql). Los tipos se escriben sin
tamaño (por ejemplo `varchar` en lugar de `varchar(150)`) porque Mermaid no admite comas en el tipo.

| Grupo | Tablas | Origen |
|---|---|---|
| Cuentas y boticas | `usuario`, `botica`, `producto`, `token_usuario` | `schema.sql` y `v2` |
| Catálogo maestro | `categoria`, `principio_activo`, `medicamento`, `grupo_equivalencia`, `medicamento_grupo`, `consulta_comparacion`, `favorito` | `v3` (columnas nuevas en `v4` y `v6`) |
| Sprint 3 | `alerta_precio`, `busqueda`, `botica_revision` | `v4` |
| Sprint 4 | `reserva`, `resena`, `usuario_accion`, `notificacion` | `v5` y `v7` |
| Registro verificado | `codigo_correo` | `v9` |

Relaciones que conviene leer con cuidado:

- **`usuario` – `botica` es 1 a 0..1:** `botica.usuario_id` es `unique`; cada dueño tiene como máximo una botica.
- **`producto.medicamento_id` es opcional:** un producto puede no estar enlazado al catálogo maestro.
- **`medicamento_grupo`** tiene como PK `medicamento_id` (un medicamento está en un solo grupo) y dos llaves foráneas
  **compuestas**: `(medicamento_id, principio_activo_id)` → `medicamento(id, principio_activo_id)` y
  `(grupo_id, principio_activo_id)` → `grupo_equivalencia(id, principio_activo_id)`. Así un medicamento solo puede entrar
  a un grupo de su mismo principio activo. `principio_activo_id` no tiene llave foránea propia hacia `principio_activo`.
- **`favorito`** tiene PK compuesta `(usuario_id, producto_id)`.
- **`busqueda.usuario_id`** y **`consulta_comparacion.usuario_id`** son opcionales (`on delete set null`).
- **`notificacion`**: como máximo una por reserva y tipo (`uq_notificacion_reserva_tipo`).
- **`resena`**: una por usuario y botica (`uq_resena_usuario_botica`).
- **`codigo_correo` no tiene llaves foráneas:** guarda el código del registro **antes** de que la cuenta exista.
- El RUC de `botica` no es `unique`: desde `v8`, el índice único parcial `uq_botica_ruc_aprobado` solo impide dos boticas
  `APROBADO` con el mismo RUC.
- La vista **`v_producto_busqueda`** (búsqueda del comprador) no es una tabla y no aparece en el diagrama.

```mermaid
erDiagram
    usuario ||--o| botica : "tiene"
    usuario ||--o{ token_usuario : "recibe"
    usuario ||--o{ usuario_accion : "es objeto de"
    usuario ||--o{ notificacion : "recibe"
    usuario ||--o{ reserva : "hace"
    usuario ||--o{ resena : "escribe"
    usuario ||--o{ favorito : "marca"
    usuario ||--o{ alerta_precio : "recibe"
    usuario |o--o{ busqueda : "realiza"
    usuario |o--o{ consulta_comparacion : "realiza"

    botica ||--o{ producto : "ofrece"
    botica ||--o{ botica_revision : "tiene"
    botica ||--o{ resena : "recibe"

    producto ||--o{ reserva : "se reserva en"
    producto ||--o{ favorito : "está en"
    producto ||--o{ alerta_precio : "genera"
    producto ||--o{ consulta_comparacion : "se compara en"

    reserva ||--o{ notificacion : "origina"

    principio_activo ||--o{ medicamento : "compone"
    categoria |o--o{ medicamento : "clasifica"
    principio_activo ||--o{ grupo_equivalencia : "agrupa"
    medicamento |o--o{ producto : "enlaza"
    medicamento ||--o| medicamento_grupo : "pertenece"
    grupo_equivalencia ||--o{ medicamento_grupo : "contiene"

    usuario {
        bigint id PK
        varchar nombre
        varchar correo UK
        varchar password_hash "null si solo entra con Google"
        varchar telefono
        varchar direccion
        varchar rol "COMPRADOR o DUENO_BOTICA"
        boolean correo_verificado
        boolean activo
        boolean notificaciones_precio
        timestamptz creado_en
        timestamptz actualizado_en
        varchar google_uid UK
        timestamptz suspendido_hasta
        text motivo_estado
    }

    botica {
        bigint id PK
        bigint usuario_id FK, UK
        varchar nombre_comercial
        varchar ruc
        varchar razon_social
        varchar direccion
        varchar distrito
        varchar telefono
        numeric latitud
        numeric longitud
        text licencia_url
        varchar estado "PENDIENTE, APROBADO o RECHAZADO"
        text motivo_rechazo
        timestamptz creado_en
        timestamptz actualizado_en
    }

    producto {
        bigint id PK
        bigint botica_id FK
        varchar nombre_comercial
        varchar principio_activo
        bigint medicamento_id FK "opcional"
        varchar presentacion
        numeric precio
        integer stock
        integer stock_minimo
        boolean activo
        timestamptz creado_en
        timestamptz actualizado_en
    }

    token_usuario {
        bigint id PK
        bigint usuario_id FK
        varchar token
        varchar tipo "VERIFICACION o RECUPERACION"
        timestamptz expira_en
        boolean usado
        smallint intentos
        timestamptz creado_en
    }

    categoria {
        bigint id PK
        varchar nombre
    }

    principio_activo {
        bigint id PK
        varchar nombre
        text descripcion
    }

    medicamento {
        bigint id PK
        varchar nombre_comercial
        varchar presentacion
        varchar concentracion
        bigint principio_activo_id FK
        bigint categoria_id FK "opcional"
        varchar registro_sanitario
        date fecha_vencimiento_registro
        boolean oculto
        varchar forma_farmaceutica
        varchar titular
        varchar codigo_digemid
        varchar condicion_venta
    }

    grupo_equivalencia {
        bigint id PK
        varchar nombre
        bigint principio_activo_id FK
    }

    medicamento_grupo {
        bigint medicamento_id PK, FK
        bigint grupo_id FK
        bigint principio_activo_id FK "parte de las dos FK compuestas"
    }

    consulta_comparacion {
        bigint id PK
        bigint producto_id FK
        bigint usuario_id FK "opcional"
        timestamptz fecha
    }

    favorito {
        bigint usuario_id PK, FK
        bigint producto_id PK, FK
        timestamptz fecha
        numeric precio_objetivo
        numeric ultimo_precio_avisado
    }

    alerta_precio {
        bigint id PK
        bigint usuario_id FK
        bigint producto_id FK
        numeric precio_anterior
        numeric precio_nuevo
        boolean leida
        timestamptz fecha
    }

    busqueda {
        bigint id PK
        bigint usuario_id FK "opcional"
        varchar texto
        varchar tipo "nombre o principio"
        integer resultados
        timestamptz fecha
    }

    botica_revision {
        bigint id PK
        bigint botica_id FK
        varchar estado "APROBADO o RECHAZADO"
        text motivo
        varchar revisado_por
        timestamptz fecha
    }

    reserva {
        bigint id PK
        varchar codigo UK
        bigint usuario_id FK
        bigint producto_id FK
        integer cantidad
        numeric precio_unitario
        varchar estado
        text motivo_rechazo
        timestamptz vence_en
        boolean recordatorio_enviado
        timestamptz creado_en
        timestamptz actualizado_en
    }

    resena {
        bigint id PK
        bigint botica_id FK
        bigint usuario_id FK
        smallint estrellas
        varchar comentario
        varchar respuesta
        timestamptz respondida_en
        boolean oculta
        text motivo_ocultamiento
        timestamptz creado_en
        timestamptz actualizado_en
    }

    usuario_accion {
        bigint id PK
        bigint usuario_id FK
        varchar accion "SUSPENDER, REACTIVAR o DAR_BAJA"
        text motivo
        varchar realizado_por
        timestamptz fecha
    }

    notificacion {
        bigint id PK
        bigint usuario_id FK
        varchar tipo
        varchar titulo
        varchar mensaje
        bigint reserva_id FK
        boolean leida
        timestamptz creado_en
    }

    codigo_correo {
        bigint id PK
        varchar correo
        varchar proposito "REGISTRO o VERIFICACION"
        varchar codigo_hash
        smallint intentos
        timestamptz vence_en
        timestamptz verificado_en
        varchar token_hash
        timestamptz token_vence_en
        timestamptz usado_en
        boolean anulado
        timestamptz creado_en
    }
```

---

## 3. Cronograma (Gantt)

![Diagrama de Gantt de BotiCompara](gantt.png)

Cuatro sprints entre el 5 de octubre y el 28 de noviembre de 2026. El Sprint 4 (IA, reservas, cierre y despliegue) es el
más largo: incluye el **despliegue en producción el 23/11**, la **presentación preliminar el 25/11** y termina antes de la
**sustentación del 01/12**. La imagen detalla además las etapas internas del Sprint 4.

| Sprint | Del | Al | Contenido |
|---|---|---|---|
| Sprint 1 | 05/10/2026 | 13/10/2026 | Registro de actores y catálogo |
| Sprint 2 | 14/10/2026 | 27/10/2026 | Genéricos, cercanía y favoritos |
| Sprint 3 | 29/10/2026 | 10/11/2026 | DIGEMID, mapa, alertas y reportes |
| Sprint 4 | 11/11/2026 | 28/11/2026 | IA, reservas, cierre y despliegue |

```mermaid
gantt
    title Cronograma de BotiCompara (2026)
    dateFormat YYYY-MM-DD
    axisFormat %d/%m

    section Sprints
    Sprint 1 · registro de actores y catálogo  :s1, 2026-10-05, 2026-10-14
    Sprint 2 · genéricos cercanía y favoritos   :s2, 2026-10-14, 2026-10-28
    Sprint 3 · DIGEMID mapa alertas y reportes   :s3, 2026-10-29, 2026-11-11
    Sprint 4 · IA reservas cierre y despliegue   :s4, 2026-11-11, 2026-11-29

    section Hitos
    Despliegue en producción    :milestone, m1, 2026-11-23, 0d
    Presentación preliminar     :milestone, m2, 2026-11-25, 0d
    Sustentación                :milestone, m3, 2026-12-01, 0d
```

> En Mermaid la fecha final de una tarea es exclusiva: `2026-10-14` en el Sprint 1 significa que termina el 13/10.

---

## 4. Burndown

### Sprint 1

![Burndown del Sprint 1](burndown-sprint1.png)

79 horas comprometidas y 74 completadas (94 %) entre el 05/10 y el 13/10/2026, medidas según los commits. El primer día
se avanzó más rápido que la línea ideal; a partir del 12/10 quedaron 5 horas que pasaron al Sprint 2.

### Sprint 3

![Burndown del Sprint 3](burndown-sprint3.png)

Unas 65 horas estimadas, con la estimación de lo restante tomada cada día. La línea real se mantuvo por debajo de la
ideal casi todo el sprint y llegó a cerca de 0 el 09/11, un día antes del cierre (10/11).
