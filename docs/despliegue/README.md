# Cómo desplegar BotiCompara en un servidor

Guía única, **en orden**, para poner BotiCompara en producción desde cero. Cada paso resume lo necesario y enlaza a la
guía detallada cuando existe:

| Guía detallada | Qué explica |
|---|---|
| [`docker.md`](docker.md) | La imagen Docker del backend: `Dockerfile`, `.dockerignore` y `compose.yaml`, línea por línea |
| [`render.md`](render.md) | El backend en Render: servicio, variables, Firebase, CORS, IP real, el plan gratis y el día de la demo |
| [`vercel.md`](vercel.md) | La web del dueño en Vercel: proyecto, variables, CSP, CORS y comprobación |

Así quedó en producción (diagrama completo en [`docs/diagramas/`](../diagramas/README.md#1-arquitectura)):

| Componente | Dónde | URL |
|---|---|---|
| Base de datos y licencias | Supabase (PostgreSQL 17 + Storage), región `sa-east-1` (São Paulo) | — |
| API Spring Boot | Render (Docker, plan gratis, región Virginia), detrás de Cloudflare | https://boticompara-api.onrender.com/api |
| Web del dueño y landing | Vercel (plan Hobby) | https://boticompara.vercel.app |
| Panel de administración Django | Local, en la máquina del administrador, conectado a Supabase | `http://localhost:8000/admin/` |
| App del comprador | APK de Android | — |

> **Secretos:** esta guía solo nombra las variables, nunca sus valores. Los valores van en el `.env` (que no se sube),
> en **Environment** de Render y de Vercel o en `local.properties` (ignorado por git). Nunca se copian al repositorio ni a un chat.

**Orden:** 1) base de datos → 2) backend → 3) web → 4) admin → 5) app → 6) servicios externos → 7) despertador → 8) verificación.
Los servicios externos (paso 6) dan las claves que piden los pasos 2, 4 y 5: conviene crearlos antes y tenerlos a mano.

---

## 1. Base de datos en Supabase (desde cero)

Los scripts están en [`database/`](../../database/README.md). En una base **nueva** basta `schema.sql`: ya trae lo que
agregaron las migraciones `v2` a `v9`, que son solo para actualizar una base que ya existía.

1. **Crear el proyecto** en Supabase. Región recomendada: **South America (São Paulo)**, `sa-east-1`.
2. **Crear el rol de la aplicación** en el **SQL Editor** (como `postgres`), **antes** de `schema.sql`: los permisos y las
   políticas de `schema.sql` solo se crean si el rol ya existe.

   ```sql
   create role boticompara_app login password '<contraseña segura>';  -- la contraseña no se guarda en el repo
   grant usage, create on schema public to boticompara_app;           -- create: Django crea ahí sus tablas (paso 4)
   ```

3. **Ejecutar [`schema.sql`](../../database/schema.sql)** una sola vez (si se repite, falla al crear los triggers). Crea las
   19 tablas, índices, el trigger de `actualizado_en`, la vista `v_producto_busqueda` (`security_invoker`), activa RLS en
   todas y da a `boticompara_app` los permisos y la política `app_acceso_total` de todas las tablas **menos**
   `usuario`, `botica` y `producto`.
4. **Permisos de `usuario`, `botica` y `producto`.** Esas tres políticas no están en `schema.sql` (se administran en
   Supabase, ver [`database/README.md`](../../database/README.md#rol-de-conexión-y-rls)):

   ```sql
   grant select, insert, update, delete on usuario, botica, producto to boticompara_app;
   grant usage, select on sequence usuario_id_seq, botica_id_seq, producto_id_seq to boticompara_app;
   grant select on v_producto_busqueda to boticompara_app;
   create policy app_acceso_total on usuario  for all to boticompara_app using (true) with check (true);
   create policy app_acceso_total on botica   for all to boticompara_app using (true) with check (true);
   create policy app_acceso_total on producto for all to boticompara_app using (true) with check (true);
   ```

5. **Bucket privado `licencias`:** ejecutar la última sección (**STORAGE**) de
   [`v2_segunda_mitad.sql`](../../database/v2_segunda_mitad.sql), o el archivo completo, que se puede re-ejecutar. Crea el
   bucket **privado** (`public = false`), solo PDF, JPG o PNG de hasta 5 MB.
6. **Datos de prueba (opcional):** [`seed.sql`](../../database/seed.sql) (4 usuarios, 3 boticas, 14 productos), luego
   [`seed_v3_catalogo.sql`](../../database/seed_v3_catalogo.sql), [`datos_prueba_receta.sql`](../../database/datos_prueba_receta.sql)
   y [`datos_prueba_resenas.sql`](../../database/datos_prueba_resenas.sql). Si el repositorio es público, **cambiar la
   contraseña** de las cuentas de prueba en la base de producción. El catálogo de DIGEMID se carga desde el admin
   ([`backend-admin/README.md`](../../backend-admin/README.md#carga-del-catálogo-digemid-h46)).
7. **Después del primer `migrate` de Django (paso 4):** ejecutar
   [`rls_todas_las_tablas.sql`](../../database/rls_todas_las_tablas.sql) como `postgres`, para activar RLS en las tablas
   que crea Django. Con `boticompara_app` falla: no es dueño de todas las tablas.

**Datos de conexión** (Supabase → **Connect**): se usa el **pooler**, con el usuario `boticompara_app.<ref-del-proyecto>`
y SSL `require`. Van en `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` y `DB_SSLMODE`.
**Storage:** `SUPABASE_URL` y la **secret key** (Project Settings → API Keys), que solo usan el backend y el admin.

Comprobación (debe dar 4 filas si se cargó el seed, la primera Paracetamol Genérico de FarmaVida):

```sql
select nombre_comercial, precio, botica_nombre from v_producto_busqueda
where lower(principio_activo) like '%paracetamol%' order by precio;
```

La API automática de Supabase (`anon`, `authenticated`) no tiene acceso a nada: todo pasa por Spring Boot y Django.

---

## 2. Backend (Spring Boot) con Docker en Render

Detalle: [`render.md`](render.md) (y cómo está hecha la imagen en [`docker.md`](docker.md)).

1. Render → **New → Web Service** (o **New → Blueprint** con [`render.yaml`](../../render.yaml)) desde el repositorio de GitHub:
   lenguaje **Docker**, rama `main`, región **Virginia** (la más cercana a São Paulo; no se cambia después), Root Directory
   `backend-usuario`, Dockerfile `./Dockerfile`, plan **Free**, Health Check Path **`/api/salud`** y Auto-Deploy apagado.
2. Cargar las variables (tabla de abajo). `PORT` no se pone: la da Render. No dejar variables creadas y vacías.
3. **Firebase:** subir el JSON de la cuenta de servicio como **Secret File** `firebase.json` y **después** poner
   `FIREBASE_CREDENTIALS_PATH` y `FIREBASE_PROJECT_ID` ([sección 5 de `render.md`](render.md#5-firebase-login-con-google)).
4. **Correos:** el plan gratis bloquea los puertos 25, 465 y 587; con Resend se usa el **2587** en `MAIL_PORT`.
5. **IP real:** el tráfico llega por Cloudflare; `SERVER_TOMCAT_REMOTEIP_REMOTEIPHEADER=CF-Connecting-IP` (ya fijo en
   `render.yaml`) hace que los límites de intentos vean la IP del cliente
   ([sección 7 de `render.md`](render.md#7-el-límite-de-login-ve-la-ip-real)).
6. **Deploy** y comprobar `https://boticompara-api.onrender.com/api/salud` → `{"estado":"OK"}`.
7. Cuando exista la web (paso 3), poner su URL en `CORS_ORIGINS`.

Variables del backend (de [`application.properties`](../../backend-usuario/src/main/resources/application.properties),
[`.env.example`](../../.env.example) y [`render.yaml`](../../render.yaml)):

| Grupo | Variables |
|---|---|
| Base de datos | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `DB_SSLMODE` |
| Sesiones, CORS e IP | `JWT_SECRET`, `CORS_ORIGINS`, `SERVER_TOMCAT_REMOTEIP_REMOTEIPHEADER` |
| Storage (licencias) | `SUPABASE_URL`, `SUPABASE_SECRET_KEY`, `SUPABASE_BUCKET_LICENCIAS` |
| Correo (Resend) | `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM`, `APP_BASE_URL` |
| RUC (Decolecta) | `RUC_API_URL`, `RUC_API_TOKEN` |
| Asistente (Gemini) | `GEMINI_API_KEY`, `GEMINI_MODEL` |
| Login con Google (Firebase) | `FIREBASE_CREDENTIALS_PATH`, `FIREBASE_PROJECT_ID` |
| Tareas programadas (opcionales) | `ALERTA_STOCK_HABILITADA`, `ALERTA_STOCK_CRON`, `RESERVAS_VENCER_HABILITADA`, `CODIGOS_LIMPIAR_HABILITADA` |
| Arranque (opcional) | `JAVA_TOOL_OPTIONS` |

Qué hace cada una y qué pasa si falta: [tabla de la sección 3 de `render.md`](render.md#3-variables-de-entorno).

---

## 3. Web del dueño en Vercel

Detalle: [`vercel.md`](vercel.md).

1. Vercel → **Add New → Project** → importar el repositorio, **Root Directory `web-usuario`**. El resto (Vite, `npm ci`,
   `npm run build`, `dist`) lo toma de [`web-usuario/vercel.json`](../../web-usuario/vercel.json).
2. Variables (de [`web-usuario/.env.example`](../../web-usuario/.env.example)) **antes** de desplegar; se leen al construir:

   | Variable | Nota |
   |---|---|
   | `VITE_API_URL` | La URL de la API, con `/api` y sin `/` al final |
   | `VITE_USE_MOCK` | `false` (en producción el simulador nunca entra) |

   Todo lo `VITE_` queda visible en el navegador: nunca poner claves ahí.
3. **CSP:** el origen del backend (`https://boticompara-api.onrender.com`) ya está primero en `connect-src` de
   `vercel.json`. Si cambia la URL del backend, se cambia con un commit
   ([sección 4 de `vercel.md`](vercel.md#4-csp-el-origen-del-backend-en-render)).
4. **CORS:** en Render, `CORS_ORIGINS` con la URL de Vercel (`https://`, sin `/` final) y reiniciar el backend.
5. Comprobar: login, catálogo, pedidos, asistente, el mapa del registro y recargar (F5) en `/panel/pedidos`.

---

## 4. Panel de administración (Django)

Detalle: [`backend-admin/README.md`](../../backend-admin/README.md#puesta-en-marcha).

En el proyecto el panel **no se publicó en internet**: el administrador lo ejecuta en su máquina, conectado a la base de
producción de Supabase. Requisito: Python 3.12+.

```bash
cp .env.example .env            # en la RAÍZ del repo; Django lee ese .env
cd backend-admin
python -m venv venv && source venv/bin/activate     # Windows: venv\Scripts\activate
pip install -r requirements.txt
python manage.py migrate        # solo las tablas internas de Django (auth_*, django_*)
python manage.py createsuperuser
python manage.py runserver      # http://localhost:8000/admin/
```

Después del **primer** `migrate`, ejecutar `database/rls_todas_las_tablas.sql` (paso 1.7).

Variables del admin (de [`config/settings.py`](../../backend-admin/config/settings.py) y [`.env.example`](../../.env.example)):

| Grupo | Variables |
|---|---|
| Django | `DJANGO_DEBUG` (`False` en producción), `DJANGO_SECRET_KEY` (obligatoria sin DEBUG), `DJANGO_ALLOWED_HOSTS` |
| Base de datos | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `DB_SSLMODE` |
| Ver licencias | `SUPABASE_URL`, `SUPABASE_SECRET_KEY`, `SUPABASE_BUCKET_LICENCIAS` |
| Correo al dueño | `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM` |

> Para publicarlo en un servidor harían falta, además, un servidor WSGI (por ejemplo gunicorn), servir los estáticos
> (`collectstatic`), HTTPS y una caché compartida para el límite de intentos de django-axes. **No se hizo ni se probó.**

---

## 5. App Android (comprador)

1. Abrir `app-movil/` en Android Studio.
2. En `app-movil/local.properties` (ignorado por git; lo lee [`app/build.gradle.kts`](../../app-movil/app/build.gradle.kts)):

   | Clave | Qué es |
   |---|---|
   | `BASE_URL` | URL de la API **con `/` al final**: `https://boticompara-api.onrender.com/api/`. Sin ella usa `http://10.0.2.2:8080/api/` (la API local vista desde el emulador) |
   | `MAPS_API_KEY` | Clave de Google Maps SDK for Android; va al `AndroidManifest.xml` como `com.google.android.geo.API_KEY` |

3. Copiar `google-services.json` (Firebase, paso 6) en `app-movil/app/`. También está ignorado por git.
4. **Restringir la clave de Maps** en Google Cloud Console → **APIs y servicios → Credenciales**:
   - **Restricción de aplicación:** Apps para Android, con el paquete **`com.boticompara.app`** y la **huella SHA-1** del
     keystore que firma el APK. Se obtiene con `./gradlew signingReport` (en `app-movil/`) o con `keytool -list -v`
     sobre el keystore. El APK de depuración usa el keystore de debug de cada computadora: cada máquina que compile
     el APK tiene su propia SHA-1 y hay que agregarla.
   - **Restricción de API:** solo **Maps SDK for Android**.
   - La misma SHA-1 se registra en Firebase (configuración de la app Android) para que funcione el login con Google.
5. **Generar el APK:** en Android Studio, **Build → Build Bundle(s) / APK(s) → Build APK(s)** (en versiones nuevas,
   **Build → Generate App Bundles or APKs → Generate APKs**), o `./gradlew assembleDebug`. El archivo queda en
   `app-movil/app/build/outputs/apk/debug/app-debug.apk`.
6. Instalar el APK en el celular y probar el login y la búsqueda contra la API de Render.

---

## 6. Servicios externos

| Servicio | Para qué | Qué hacer | Dónde va |
|---|---|---|---|
| **Resend** | Correos (código de registro, recuperar contraseña, stock bajo, aprobación de la botica) | Agregar y **verificar el dominio** del remitente (registros DNS que indica Resend) y crear una API key | Backend y admin: `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` (la API key), `MAIL_FROM` (una dirección del dominio verificado) |
| **Decolecta** | Consulta del RUC en SUNAT (H2) | Crear la cuenta y el token | Backend: `RUC_API_URL`, `RUC_API_TOKEN`. Sin token, el RUC solo se valida localmente |
| **Google Gemini** | Asistente con IA (H68) | Crear la clave en Google AI Studio | Backend: `GEMINI_API_KEY`, `GEMINI_MODEL`. Sin clave, `POST /chat` responde 503 |
| **Firebase** | Login con Google (H67) | Crear el proyecto, activar **Authentication → Google**, registrar la app Android (`com.boticompara.app` + SHA-1) y generar la clave de una **cuenta de servicio** | App: `google-services.json`. Backend: el JSON de la cuenta de servicio como Secret File, `FIREBASE_CREDENTIALS_PATH` y `FIREBASE_PROJECT_ID` |
| **Google Maps** | Mapa de boticas en la app | Activar Maps SDK for Android y crear la clave restringida (paso 5) | App: `MAPS_API_KEY` |

En el proyecto el remitente es `notificaciones@boticompara.nissidev.dev` y los correos de las cuentas de prueba se
reenvían con Cloudflare a la bandeja del equipo. Cloudflare delante de la API lo pone Render: no hay que configurarlo.

---

## 7. Despertador con cron-job.org

El plan gratis de Render apaga el servicio tras 15 minutos sin peticiones, y despertarlo tarda de 1 a 5 minutos.
En [cron-job.org](https://cron-job.org): **Create cronjob** con la URL `https://boticompara-api.onrender.com/api/salud`,
método GET, **cada 10 minutos**, sin cabeceras ni datos. Crearlo con el servicio ya despierto.

Un servicio despierto todo el mes gasta 720–744 de las 750 horas gratis de la cuenta: encenderlo el día anterior a la demo
y apagarlo después. Detalle en [secciones 8 y 9 de `render.md`](render.md#8-el-plan-gratis-se-duerme-despertarlo-antes-de-la-demo).

---

## 8. Checklist después del despliegue

```bash
API=https://boticompara-api.onrender.com/api
WEB=https://boticompara.vercel.app
```

- [ ] **Salud:** `curl -i $API/salud` → **200** `{"estado":"OK"}`.
- [ ] **Base de datos:** `curl -s -o /dev/null -w '%{http_code}\n' $API/productos/7/alternativas` → 200 (con el seed).
- [ ] **Protección:** `curl -s -o /dev/null -w '%{http_code}\n' $API/usuarios/me` → 401.
- [ ] **Código de registro por correo:** en la web o la app, registrarse con un correo propio. `POST /auth/registro/codigo`
      debe responder 200 y el código de 6 dígitos debe llegar. Un 503 significa que el correo no salió (revisar
      `MAIL_*` y el puerto 2587 en **Logs** de Render).
- [ ] **Login:** entrar en la web con un dueño y en la app con un comprador.
- [ ] **CORS:** debe devolver la URL de la web; con otro `Origin`, nada.

  ```bash
  curl -si -X OPTIONS $API/auth/login -H "Origin: $WEB" -H 'Access-Control-Request-Method: POST' \
    | grep -i access-control-allow-origin
  ```

- [ ] **CSP:** `curl -sI $WEB/panel/pedidos | grep -i content-security-policy` muestra la política y su `connect-src`
      empieza por `https://boticompara-api.onrender.com`. En el navegador, la consola no muestra errores de CSP.
- [ ] **IP real:** 6 logins fallidos seguidos con un correo inexistente y un `X-Forwarded-For` inventado →
      `401 401 401 401 401 429`; desde otra red, el mismo correo sigue dando 401
      ([pruebas de la sección 7 de `render.md`](render.md#7-el-límite-de-login-ve-la-ip-real)).
- [ ] **Licencias:** subir una licencia desde la web y abrirla con **Ver licencia** en el admin.
- [ ] **Firebase:** `POST /auth/google` con un token inventado → 401 (503 = Firebase sin configurar).

---

## Alternativa: servidor propio (VPS) con Docker Compose

> **En el proyecto se desplegó en Render (backend) y Vercel (web).** Esta alternativa se basa en
> [`compose.yaml`](../../compose.yaml), que se usa para correr el backend en local, y **no se probó en un servidor**.

Sirve para un VPS con Linux (Ubuntu, por ejemplo) y Docker. La base de datos sigue en Supabase (paso 1).

1. Instalar Docker Engine con el plugin Compose y clonar el repositorio.
2. Crear el `.env` en la **raíz** del repo con las variables del backend (paso 2). `compose.yaml` lo carga con `env_file`.
3. Si se usa login con Google, copiar el JSON de la cuenta de servicio en `secretos/firebase.json`: `compose.yaml` monta
   `./secretos` en `/secretos` (solo lectura) y fija `FIREBASE_CREDENTIALS_PATH=/secretos/firebase.json`.
4. Construir y levantar: `docker compose up -d --build`. La API queda en el puerto 8080 del servidor, con 512 MB de memoria.
5. Poner delante un **proxy inverso con HTTPS** (Nginx o Caddy con Let's Encrypt) que reenvíe al `localhost:8080`, y
   no abrir el 8080 al público en el firewall.
6. Ajustes respecto a Render:
   - `compose.yaml` tiene `restart: "no"`; en un servidor convendría `unless-stopped` para que la API vuelva tras un reinicio.
   - **No** usar `SERVER_TOMCAT_REMOTEIP_REMOTEIPHEADER=CF-Connecting-IP` si no hay Cloudflare delante: cualquiera
     podría inventar esa cabecera. Sin ella, Tomcat toma la IP de `X-Forwarded-For` que pone el proxy local. Repetir
     las pruebas de IP real del checklist.
   - `CORS_ORIGINS` con la URL de la web, y `APP_BASE_URL` con la URL pública de la API.
   - Con un VPS no hace falta el despertador (paso 7) ni el puerto 2587 del correo.
7. La web puede seguir en Vercel (cambiando `VITE_API_URL` y el `connect-src` de `vercel.json`) o servirse desde el
   mismo proxy con el `dist/` de `npm run build`, copiando las cabeceras de seguridad de `vercel.json` y enviando todas
   las rutas a `index.html`.

Comandos de Docker y Compose explicados: [`docker.md`](docker.md#5-comandos).
