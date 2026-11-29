# BotiCompara

Plataforma para comparar precios de medicamentos entre boticas. El comprador busca un medicamento
por nombre comercial o por principio activo y ve en qué boticas aprobadas hay stock y a qué precio.
Los dueños registran su botica (RUC validado, ubicación y licencia de funcionamiento) y administran
su catálogo. Un administrador revisa y aprueba las boticas antes de que sus productos aparezcan en
las búsquedas.

## En producción

| Componente | URL |
|---|---|
| Web del dueño de botica y landing (Vercel) | https://boticompara.vercel.app |
| API REST (Render) | https://boticompara-api.onrender.com/api (salud: [`/api/salud`](https://boticompara-api.onrender.com/api/salud)) |
| App del comprador | APK de Android generado desde [`app-movil/`](app-movil/) |
| Panel de administración (Django) | Se ejecuta en local, conectado a la base de producción |

La API está en el plan gratis de Render: si estuvo 15 minutos sin uso, la primera petición tarda unos minutos en responder.

## Arquitectura

![Arquitectura de BotiCompara](docs/diagramas/arquitectura.png)

Monorepo con cuatro aplicaciones que comparten **una sola base PostgreSQL en Supabase**. Diagramas de arquitectura,
MER y Gantt (imagen y Mermaid) en [`docs/diagramas/`](docs/diagramas/README.md).

- La web y el móvil **solo** hablan con Spring Boot, siguiendo el contrato de [`docs/API.md`](docs/API.md).
- El administrador no usa la API: trabaja en el panel de Django, conectado directo a la BD.
- No se usa la API automática de Supabase: todas las tablas tienen RLS y solo el rol de las
  aplicaciones (`boticompara_app`) tiene acceso. Detalle en [`database/README.md`](database/README.md).
- La búsqueda del comprador lee de la vista `v_producto_busqueda`: solo productos activos, con stock
  y de boticas `APROBADO`.
- Las licencias de funcionamiento se guardan en el bucket **privado** `licencias` de Supabase Storage.
- Servicios externos: Google Gemini (asistente), Decolecta (RUC en SUNAT), Resend (correos), Firebase (login con
  Google), Google Maps (mapa de la app) y cron-job.org (mantiene despierta la API).
- Los correos salen por SMTP de Resend desde `notificaciones@boticompara.nissidev.dev`. Los usuarios de prueba reciben
  en buzones reales: sus correos `@boticompara.nissidev.dev` se reenvían (Cloudflare) a la bandeja del equipo.

## Documentación

| Documento | Contenido |
|---|---|
| [`docs/despliegue/README.md`](docs/despliegue/README.md) | **Cómo desplegar en un servidor**, paso a paso: Supabase, Render, Vercel, Django, APK, servicios externos y verificación |
| [`docs/diagramas/`](docs/diagramas/README.md) | Arquitectura, MER, Gantt y burndown |
| [`docs/API.md`](docs/API.md) | Contrato de la API REST |
| [`docs/seguridad/`](docs/seguridad/) | Decisiones de seguridad y escaneos de los sprints 3 y 4 |
| [`docs/pruebas/`](docs/pruebas/) | Evidencias de pruebas por historia (sprints 3 y 4) |
| [`database/README.md`](database/README.md) | Scripts de la base, orden de ejecución, rol y RLS |

## Carpetas y responsables

| Carpeta | Qué es | Tecnología | Puerto | Responsable |
|---|---|---|---|---|
| [`database/`](database/) | Esquema, migraciones, datos de prueba y RLS | PostgreSQL (Supabase) | — | Guillermo |
| [`backend-usuario/`](backend-usuario/) | API REST de compradores y dueños, JWT | Spring Boot 3 (Java 17, Maven) | 8080 | Alexander |
| [`backend-admin/`](backend-admin/) | Panel para aprobar o rechazar boticas | Django 5.2 (Python 3.12+) | 8000 | Guillermo |
| [`web-usuario/`](web-usuario/) | Panel web del dueño de botica | React 19 + Vite | 5173 | Guillermo |
| [`app-movil/`](app-movil/) | App Android del comprador | Kotlin + Jetpack Compose | — | Mijael |
| [`docs/`](docs/) | Contrato de la API, despliegue, diagramas, seguridad y pruebas | Markdown | — | Guillermo |


## Cómo levantar el proyecto

La BD ya está creada en Supabase. Para una base nueva, el orden de los scripts está en
[`database/README.md`](database/README.md).

Las variables de entorno están en [`.env.example`](.env.example) (BD, `JWT_SECRET`, Supabase Storage
y correo). Copiarlo como `.env` donde indica cada módulo y completarlo con los datos que Guillermo
comparte por privado. **Nunca subir un `.env` ni claves al repositorio.**

### 1. API Spring Boot (`backend-usuario/`) → http://localhost:8080/api

Requisitos: Java 17+ y Maven 3.9+. El `.env` va **dentro de `backend-usuario/`**.

```bash
cd backend-usuario
cp ../.env.example .env        # y completarlo
mvn spring-boot:run            # o ./mvnw spring-boot:run
```

### 2. Panel de administración Django (`backend-admin/`) → http://localhost:8000/admin/

Requisitos: Python 3.12+. Lee el `.env` de la **raíz del repo**.

```bash
cp .env.example .env           # en la raíz, y completarlo
cd backend-admin
python -m venv venv
source venv/bin/activate       # Windows: venv\Scripts\activate
pip install -r requirements.txt
python manage.py migrate       # solo tablas internas de Django
python manage.py createsuperuser
python manage.py runserver
```

### 3. Web del dueño de botica (`web-usuario/`) → http://localhost:5173

Requisitos: Node.js 20+. El puerto 5173 es el origen permitido por CORS en la API.

```bash
cd web-usuario
npm install
cp .env.example .env           # VITE_USE_MOCK=false para usar la API real de :8080
npm run dev
```

Con `VITE_USE_MOCK=true` la web funciona sin backend, con datos simulados en memoria.

### 4. App móvil (`app-movil/`)

Abrir `app-movil/` en Android Studio. La configuración va en `app-movil/local.properties` (no se sube al repositorio):

| Clave | Para qué |
|---|---|
| `BASE_URL` | URL de la API, con `/` al final. Si falta, usa `http://10.0.2.2:8080/api/` (la API local vista desde el emulador) |
| `MAPS_API_KEY` | Clave de Google Maps SDK for Android, para el mapa de boticas |

El login con Google necesita además `app-movil/app/google-services.json` de Firebase (tampoco se sube). Cómo restringir
la clave de Maps y generar el APK: [`docs/despliegue/README.md`](docs/despliegue/README.md#5-app-android-comprador).

## Usuarios de prueba

Datos de [`database/seed.sql`](database/seed.sql). **Las contraseñas se comparten por privado con el docente.**
Los correos son reales: lo que les envía la aplicación llega a la bandeja del equipo.

| Correo | Rol | Situación |
|---|---|---|
| rosa@boticompara.nissidev.dev | DUENO_BOTICA | Botica Salud Total, APROBADO |
| jorge@boticompara.nissidev.dev | DUENO_BOTICA | FarmaVida, APROBADO (tiene un producto agotado: stock bajo) |
| lucia@boticompara.nissidev.dev | DUENO_BOTICA | Botica Nueva Era, RECHAZADO (para probar la corrección y el reenvío) |
| carlos@boticompara.nissidev.dev | COMPRADOR | Para probar el móvil |

Los administradores de Django no están en el seed: se crean con `createsuperuser`.

## Estado del proyecto

Cuatro sprints entre el 5 de octubre y el 28 de noviembre de 2026 (cronograma en
[`docs/diagramas/`](docs/diagramas/README.md#3-cronograma-gantt)).

| Sprint | Fechas | Contenido | Estado |
|---|---|---|---|
| Sprint 1 | 05/10 – 13/10 | Registro de compradores, dueños y boticas (RUC, ubicación y licencia), aprobación desde el admin, catálogo de productos y búsqueda | Terminado |
| Sprint 2 | 14/10 – 27/10 | Genéricos y equivalentes (catálogo maestro), cercanía y favoritos | Terminado |
| Sprint 3 | 29/10 – 10/11 | Catálogo DIGEMID, mapa, alertas de precio y reportes del admin | Terminado ([pruebas](docs/pruebas/sprint3/README.md)) |
| Sprint 4 | 11/11 – 28/11 | Asistente con IA, reservas y pedidos, reseñas, gestión de usuarios, login con Google, registro con correo verificado, seguridad y **despliegue en producción (23/11)** | Terminado ([pruebas](docs/pruebas/sprint4/)) |

## Privacidad (H21)

BotiCompara **no pide datos de salud ni historial clínico**. Verificado en el Sprint 1:

- **Web (`web-usuario/`):** el registro de cuenta pide solo nombre, correo, teléfono (opcional) y
  contraseña; el registro de botica, solo datos comerciales (nombre, RUC, razón social, dirección,
  distrito, teléfono, ubicación y licencia de funcionamiento). Debajo del registro se muestra
  "BotiCompara no te pide datos de salud ni historial clínico."
- **API ([`docs/API.md`](docs/API.md)):** `POST /auth/registro` recibe nombre, correo, contraseña,
  teléfono y rol, y deja escrito que nunca se piden datos de salud.
- **Base de datos:** la tabla `usuario` de [`database/schema.sql`](database/schema.sql) no tiene
  columnas de salud.
- **Móvil (`app-movil/`):** el registro pide solo correo, nombre, contraseña y teléfono (opcional), y muestra el
  mismo aviso de que no se piden datos de salud.

## Regla de la base de datos

**La estructura de la BD se define solo en [`database/schema.sql`](database/schema.sql)**, que es la
estructura completa para una base nueva. Los cambios sobre la base que ya existe van en un script de
migración aparte (por ejemplo `database/v2_segunda_mitad.sql`). Spring Boot usa `ddl-auto=validate` y
Django usa modelos `managed = False`, así que ninguno crea ni altera tablas. Si necesitas un cambio en
la BD, abre un Pull Request y avisa a Guillermo, que lo aplica en Supabase.

## Ramas

`main` siempre debe funcionar. Cada grupo de historias se trabaja en una rama `feature/...` y entra a
`main` por Pull Request; nunca hay commits directos a `main`.

## Formato de commits

En español, cortos y explicativos:

```
tipo(capa): qué se hizo
```

- **tipo:** `feat` (funcionalidad), `fix` (corrección), `docs` (documentación), `style` (formato o estilo),
  `refactor`, `test`, `build` (dependencias o configuración). Nunca usar `chore`.
- **capa:** `bd`, `api`, `backend`, `admin`, `web`, `movil`, `estructura`

Ejemplos:

```
feat(backend): agrega login con JWT
fix(movil): corrige orden de resultados por precio
docs(api): documenta errores de /productos
```
